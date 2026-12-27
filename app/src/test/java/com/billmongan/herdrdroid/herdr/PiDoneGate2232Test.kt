package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.32: pi's permission prompt sat for hours while herdr called the pane done, with no card and no
 * alert. The pane list must show such a pane as needing you, from the screen it already reads.
 */
class PiDoneGate2232Test {
    private fun read(name: String) = checkNotNull(javaClass.getResource("/screens/pi/hd2232/$name.txt")).readText()
    private val screen = read("done-gate-94")
    private fun pane(status: Status) = Pane(id = "p1", tabId = "t1", workspaceId = "w1", agent = "pi", status = status, title = "pi", cwd = "/work")
    private fun marked(text: String, status: Status) = markScreenNeedsYou(listOf(pane(status)), mapOf("p1" to text)).single().status

    @Test fun aLivePromptNeedsYouWhileHerdrSaysDoneOrIdle() {
        for (s in listOf(Status.DONE, Status.IDLE, Status.WORKING)) assertEquals("$s", Status.NEEDS_YOU, marked(screen, s))
        assertNotNull(activePiQuestion(screen, "1.10.0"))
    }

    /** As seen live: "No" directly over pi's folder row, with no hint, closing rule or token row. */
    @Test fun thePromptWithoutItsHintStillNeedsYou() {
        val bare = read("done-gate-nohint-94")
        for (text in listOf(bare, bare.trimEnd() + "\n↑1k ↓1k 1.0%/1.0M (auto)\n")) {
            for (s in listOf(Status.DONE, Status.IDLE)) assertEquals("$s", Status.NEEDS_YOU, marked(text, s))
            val p = checkNotNull(activePiQuestion(text, "1.10.0"))
            assertEquals(listOf("Yes", "No"), p.choices.map { it.label })
            assertEquals("1", p.selected)
            assertTrue(p.question, p.question.startsWith("Run this shell command?") && "docker run" in p.question)
        }
    }

    @Test fun aQuotedOrScrolledPromptIsNoCard() {
        val quoted = screen.trimEnd() + "\n\n Done. That was the prompt.\n\n${"─".repeat(94)}\n\n${"─".repeat(94)}\n~/agents/pi (branch)\n↑1k ↓1k 1.0%/1.0M (auto)\n"
        assertNotEquals(Status.NEEDS_YOU, marked(quoted, Status.DONE))
        assertNull(activePiQuestion(quoted, "1.10.0"))
        val rule = "─".repeat(94)
        for (text in listOf(
            " Run this shell command?\n ls\n\n → Yes\n   No\n\n$rule\n\n$rule\n~/agents/pi (branch)\n",
            read("done-gate-nohint-94").trimEnd() + "\n Done.\n",
        )) {
            assertNotEquals(text, Status.NEEDS_YOU, marked(text, Status.DONE))
            assertNull(text, activePiQuestion(text, "1.10.0"))
        }
    }

    private val bare = read("done-gate-nohint-94").trimEnd()
    private val folder = "~/agents/pi (branch)"
    private fun assertCard(text: String) {
        assertEquals(text, Status.NEEDS_YOU, marked(text, Status.DONE))
        assertEquals(text, listOf("Yes", "No"), activePiQuestion(text, "1.10.0")?.choices?.map { it.label })
    }
    private fun assertNoCard(text: String) {
        assertNotEquals(text, Status.NEEDS_YOU, marked(text, Status.DONE))
        assertNull(text, activePiQuestion(text, "1.10.0"))
    }

    @Test fun arrowsElsewhereInTheReadDoNotHideIt() {
        assertCard(" \u2191\u2193 keys move the list\n$bare")
        assertCard(bare.replace("tail -50", "grep \u2191\u2193 | tail -50"))
        assertCard(" \u2191\u2193 navigate  enter select  escape/ctrl+c cancel\n\n Done.\n$bare")
    }

    @Test fun blankRowsBetweenTheOptionsAndTheFolderRow() {
        for (n in 0..30 step 10) assertCard(bare.substringBeforeLast(folder).trimEnd() + "\n".repeat(n + 1) + folder)
    }

    @Test fun widgetAndStatusRowsUnderTheStatsRow() {
        val stats = "$bare\n\u21911k \u21931k 1.0%/1.0M (auto)"
        assertCard("$stats\n widget: build ok")
        assertCard("$stats\n status: idle\n widget: build ok")
    }

    /** The command is taller than the read, so the dialog's top rule and question are not in it. */
    @Test fun aPromptTallerThanTheReadIsShownButNotAnswerable() {
        val tail = bare.substring(bare.indexOf(" cd /work/project"))
        val cut = (1..30).joinToString("") { " echo step-$it &&\n" } + tail
        for (s in listOf(Status.DONE, Status.IDLE)) assertEquals("$s", Status.NEEDS_YOU, marked(cut, s))
        for (p in listOf(activePiQuestion(cut, "1.10.0"), detectPrompt(cut, blocked = false, agent = "pi"))) {
            checkNotNull(p)
            assertTrue(p.topOffScreen)
            assertTrue(p.terminalReview)
            assertTrue(p.choices.isEmpty())
            assertTrue(p.question, "off screen" in p.question)
        }
    }

    @Test fun outputThatOnlyLooksLikeThePromptIsNoCard() {
        val rule = "\u2500".repeat(94)
        assertNoCard("$rule\n\n Pick one?\n\n\u2192 Yes\nNo\n/tmp/demo\n")
        assertNoCard("$rule\n\n Pick one?\n\n \u2192 Yes\n   No\n  /tmp/demo\n")
        assertNoCard("$rule\n Hello\n \u2192 Yes\n   No\n$folder\n")
    }

    @Test fun thePromptWithoutItsHintWakesTheBackgroundWatch() {
        val wake = Regex(checkNotNull(screenWakeRegex("pi")))
        assertTrue(wake.containsMatchIn(bare))
        assertTrue(wake.containsMatchIn(bare.replace(" \u2192 Yes\n   No", "   Yes\n \u2192 No")))
        assertFalse(wake.containsMatchIn(" Yes, that works.\n$folder\n"))
    }

    private val rule94 = "\u2500".repeat(94)

    private fun assertReviewOnly(text: String) {
        for (s in listOf(Status.DONE, Status.IDLE)) assertEquals(text, Status.NEEDS_YOU, marked(text, s))
        for (p in listOf(activePiQuestion(text, "1.10.0"), detectPrompt(text, blocked = false, agent = "pi"))) {
            checkNotNull(p) { text }
            assertTrue(text, p.topOffScreen && p.terminalReview && p.choices.isEmpty())
        }
    }

    /** A command can print a rule; pi pads it, so it is never the dialog's top rule, which starts at column 0. */
    @Test fun aRuleRowInsideTheCommandIsNotTheTopOfTheDialog() {
        for (row in listOf(" \u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500", " $rule94")) {
            for (whole in listOf(screen, bare)) {
                val text = whole.replace("\n com.example.demo.HintTest", "\n$row\n com.example.demo.HintTest")
                assertNotEquals(whole, text)
                val p = checkNotNull(activePiQuestion(text, "1.10.0"))
                assertEquals(listOf("Yes", "No"), p.choices.map { it.label })
                assertTrue(p.question, p.question.startsWith("Run this shell command?") && "docker run" in p.question && "HintTest" in p.question)
                assertReviewOnly(text.substring(text.indexOf(" cd /work/project")))
            }
        }
    }

    /** 2.2.31 showed this with live Yes and No and nothing said about the missing start. */
    @Test fun aTallPromptThatStillShowsItsHintIsNotAnswerable() {
        val tail = screen.substring(screen.indexOf(" cd /work/project"))
        assertReviewOnly(tail)
        assertReviewOnly((1..60).joinToString("") { " echo step-$it &&\n" } + tail)
    }

    @Test fun aCutPromptOfOnlyAFewRowsIsStillShown() {
        for (whole in listOf(screen, bare)) assertReviewOnly(whole.substring(whole.indexOf(" com.example.demo.HintTest")))
        assertReviewOnly(" ls\n\n \u2192 Yes\n   No\n$folder\n")
    }

    /** pi 1.10.0, captured live: a dialog a little taller than the screen loses its hint and rule at the bottom. */
    @Test fun aLiveClippedDialogKeepsItsCard() {
        val text = read("live-1.10.0-clipped-94x28")
        assertCard(text)
        assertTrue(activePiQuestion(text, "1.10.0")!!.question.startsWith("Run this shell command?"))
    }

    /** pi passes a command's cursor escapes and backspaces through, so a row of it can start at column 0. */
    @Test fun aCutPromptWithAnUnpaddedRowIsNotAnswerable() {
        for (whole in listOf(screen, bare)) {
            val odd = whole.replace("\n com.example.demo.HintTest", "\ncol-one-by-escape\n com.example.demo.HintTest")
            assertNotEquals(whole, odd)
            assertReviewOnly(odd.substring(odd.indexOf(" cd /work/project")))
            val p = checkNotNull(activePiQuestion(odd, "1.10.0"))
            assertEquals(listOf("Yes", "No"), p.choices.map { it.label })
            assertTrue(p.question, p.question.startsWith("Run this shell command?") && "col-one-by-escape" in p.question)
        }
    }

    /** pi 1.10.0, live, 28 rows: n command rows. A dialog taller than its space is clipped at the bottom. */
    private fun live(n: Int) = read("live-1.10.0-h$n-94x28")

    /** The rule, the stats row or the hint are clipped, but the question and both options are whole. */
    @Test fun aDialogClippedUnderItsOptionsIsStillAnswerable() {
        for (n in listOf(10, 16, 18, 19)) {
            assertCard(live(n))
            val p = activePiQuestion(live(n), "1.10.0")!!
            assertTrue("$n", p.question.startsWith("Run this shell command?") && "step-${n - 1}" in p.question)
        }
    }

    @Test fun aDialogClippedIntoItsOptionsOrCommandIsReviewOnly() {
        for (n in listOf(21, 22, 40)) {
            val text = live(n)
            for (s in listOf(Status.DONE, Status.IDLE, Status.WORKING)) assertEquals("$n $s", Status.NEEDS_YOU, marked(text, s))
            for (p in listOf(activePiQuestion(text, "1.10.0"), detectPrompt(text, blocked = false, agent = "pi"))) {
                checkNotNull(p) { "$n" }
                assertTrue("$n", p.terminalReview && p.choices.isEmpty() && !p.topOffScreen)
                assertTrue(p.question, "off screen" in p.question && "Terminal" in p.question)
            }
            assertTrue("$n", Regex(checkNotNull(screenWakeRegex("pi"))).containsMatchIn(text))
        }
    }

    @Test fun ordinaryOutputAndOldPromptsAreNoClippedCard() {
        val r = "\u2500".repeat(94)
        val footer = "~/work/demo\n0.0%/1.0M (auto)   demo-model\n"
        val editor = "$r\n\n$r\n$footer"
        val history = live(22).substringBeforeLast("~/work/demo")
        for (text in listOf(
            editor,
            "$history\n Done.\n\n$editor",
            "$history\n$editor",
            " The prompt said:\n\n Run this shell command?\n echo step-0\n\n$editor",
            "$r\n\n Which one should I use?\n\n\u2500\u2500 \u2838 Working \u2500\u2500\u2500\u2500\n\n$editor",
            "$r\n\n$r\n~/work/demo\n",
            "$r\n Is this a draft?\n~/work/demo\n",
            "$r\n\n Listing the files.\n~/work/demo\n",
            " Run this shell command?\n echo step-0\n~/work/demo\n",
        )) assertNoCard(text)
    }
}
