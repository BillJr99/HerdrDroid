package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.PaneReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.15 (the user, 2026-12-05: "Make sure hermes pane questions and approvals render right both regular and telegram").
 * The herdr "Hermes Telegram" pane's prompt blocks as cards, from its real captures (screens/hermes-telegram:
 * captured-2.2.12-render at 134 and 60 columns, and the live idle pane of 2026-12-05).
 */
class HermesTelegramPrompt2215Test {
    private fun screen(name: String) =
        checkNotNull(javaClass.getResource("/screens/hermes-telegram/$name")) { name }.readText()

    /** [s] cut after its first row equal to [row] (and the [extra] rows after it), as the screen stood then. */
    private fun upTo(s: String, row: String, extra: Int = 0, then: String? = null): String {
        val rows = s.lines()
        val at = rows.indexOfFirst { it.trimEnd() == row }
        check(at >= 0) { "no row $row" }
        return (rows.take(at + 1 + extra) + listOfNotNull(then)).joinToString("\n")
    }

    private fun card(s: String) = HermesTelegramPrompt.detect(s)

    @Test fun onlyAnInputPromptCanPrecedeTheHeader() {
        val block = "== question #6 ==\nWhich colour?\n  #1 red\n(/answer @6 TEXT or #K, /skip @6)"
        for (prefix in listOf("user> ", "hermes> ", "  user> ", "  hermes> ")) assertNull(prefix, card(prefix + block))
        for (prefix in listOf("", "> ", "Lab phone chat about> ")) assertTrue(prefix, card(prefix + block) != null)
    }

    @Test fun aChangedOrSettledTelegramBlockCannotConfirmThePreviousCard() {
        val live = "== question #4 ==\nChoose a color?\n  #1 Blue\n(/answer @4 TEXT or #K, /skip @4)"
        val prompt = checkNotNull(card(live))
        fun read(text: String) = questionRead(text, prompt, null, null, blocked = false)
        assertTrue(read(live).complete)
        for (screen in listOf(live.replace("Blue", "Green"), live.replace("@4", "@5"),
            live.substringBefore("(/answer"), live + "\nclarify answered: Blue")) {
            assertTrue(read(screen).refused)
        }
    }

    @Test fun theNewestQuestionUnderItsPromptIsACard() {
        val c = checkNotNull(card(screen("captured-2.2.12-render/pending-134.txt")))
        assertTrue(c.hermesTelegram)
        assertFalse(c.terminalReview)
        assertEquals("Hermes Telegram question #2", c.shownParts().heading)
        assertTrue(c.question, c.question.contains("Which branch?"))
        assertEquals(listOf("main", "dev", "Skip"), c.choices.map { it.label })
        assertEquals(listOf("/answer @2 #1", "/answer @2 #2", "/skip @2"), c.choices.map { it.keys })
        assertTrue(c.choices.all { it.pressEnter })
        // Typed commands, never keys.
        assertTrue(c.choices.all { menuKeys(c, it) == null })
        // The same card through detectPrompt, for a pane with no agent; never for an agent's pane.
        assertEquals(c, detectPrompt(screen("captured-2.2.12-render/pending-134.txt"), blocked = false, agent = null))
        assertFalse(detectPrompt(screen("captured-2.2.12-render/pending-134.txt"), blocked = false, agent = "hermes")?.hermesTelegram == true)
    }

    @Test fun anApprovalOffersAllowOnceAndDenyWithItsWholeCommand() {
        val s = upTo(screen("captured-2.2.12-render/pending-134.txt"), "choices: once, session, always, deny   (/approve 1 CHOICE, /deny 1)",
            then = "Lab phone chat about>")
        val c = checkNotNull(card(s))
        assertFalse(c.terminalReview)
        assertEquals("Hermes Telegram approval #1", c.shownParts().heading)
        assertEquals("git push origin main --token=***\necho second line", c.shownParts().command)
        assertTrue(c.shownParts().details.contains("pushes to a remote"))
        assertEquals(listOf("Allow once", "Deny"), c.choices.map { it.label })
        assertEquals(listOf("/approve 1 once", "/deny 1"), c.choices.map { it.keys })
        // Session and always need the pane's typed confirmation: named, not offered.
        assertTrue(c.shownParts().details.any { it.contains("/approve 1 session or always") })
    }

    @Test fun aBlockPrintedInTheBackgroundOnThePromptsRowIsACard() {
        // The block lands after the prompt the pane was already showing ("Title> == approval #4 =="); nothing follows.
        val s = upTo(screen("captured-2.2.12-render/pending-134.txt"), "Lab phone chat about> /pending") + "\n" +
            "Lab phone chat about> == approval #4 ==\ncommand (redacted by Hermes, shown in full):\n  | make test\n" +
            "choices: once, deny   (/approve 4 CHOICE, /deny 4)"
        val c = checkNotNull(card(s))
        assertEquals(listOf("/approve 4 once", "/deny 4"), c.choices.map { it.keys })
        assertEquals("make test", c.shownParts().command)
    }

    @Test fun theHintWrappedAtSixtyColumnsIsJoined() {
        val s = upTo(screen("captured-2.2.12-render/stream-60.txt"), "choices: once, session, always, deny   (/approve 3 CHOICE,", extra = 1)
        val c = checkNotNull(card(s))
        assertEquals("rm -rf build/ && make", c.shownParts().command)
        assertEquals(listOf("/approve 3 once", "/deny 3"), c.choices.map { it.keys })
    }

    @Test fun theNewestUnsettledBlockSurvivesOutputAtBothWidths() {
        fun approval(n: Int) = "== approval #$n ==\ncommand (redacted by Hermes, shown in full):\n" +
            "  | echo $n\n-- end of command #$n --\nchoices: once, deny   (/approve $n CHOICE, /deny $n)"
        for (width in listOf(40, 80)) {
            val both = approval(7) + "\n" + approval(8)
            fun read(tail: String) = card(hardWrap("$both\n$tail", width))
            assertEquals("/deny 8", read("hermes> working")!!.choices.last().keys)
            for (note in listOf("(prompt #8 settled)", "approval #8 answered: deny", "clarify #8 skipped", "#8 was already settled; nothing was sent.")) {
                val open = checkNotNull(read("$note\nhermes> done\n  [tool] later\n  | not a command"))
                assertEquals("echo 7", open.shownParts().command)
                assertEquals(listOf("/approve 7 once", "/deny 7"), open.choices.map { it.keys })
                assertNull(read("$note\n(prompt #7 settled)"))
            }
            assertNull(read("(a pending prompt was settled)"))
            assertNull(read("approval answered: once"))
            assertNull(read("Lab> /deny"))
            assertNull(card(hardWrap("hermes> " + approval(8).replace("approval #", "approval No. "), width)))
        }
    }

    @Test fun anIdlePaneHasNoCard() {
        // The live idle pane, its session list under the bare prompt: no card.
        assertNull(card(screen("captured-2.2.15/idle-list.txt")))
        assertNull(detectPrompt(screen("captured-2.2.15/idle-list.txt"), blocked = false, agent = null))
    }

    @Test fun aCommandNotShownWholeCanOnlyBeDenied() {
        val s = "Hermes Telegram. /help for commands.\nconnected\n" +
            "> == approval #5 ==\ncommand: (too long or empty to show in full; deny only)  python3 - <<'PY' ...\n" +
            "reason: script execution\nchoices: deny   (/approve 5 CHOICE, /deny 5)\n>"
        val c = checkNotNull(card(s))
        assertEquals(listOf("Deny"), c.choices.map { it.label })
        assertEquals("/deny 5", c.choices.single().keys)
        // Even if the pane listed once, a command not shown whole is never approved from the card.
        val listed = s.replace("choices: deny ", "choices: once, deny ")
        assertEquals(listOf("Deny"), checkNotNull(card(listed)).choices.map { it.label })
    }

    @Test fun aTelegramOnlyPromptIsShownWithoutButtons() {
        val s = "> == question #6 ==\nWhich colour?\n  #1 red\n  #2 blue\n(/answer @6 TEXT or #K, /skip @6)\n" +
            "(this prompt carries no execution generation; it can only be answered in Telegram)\n>"
        val c = checkNotNull(card(s))
        assertTrue(c.terminalReview)
        assertTrue(c.choices.isEmpty())
        assertTrue(c.shownParts().details.any { it.contains("only be answered in Telegram") })
    }

    @Test fun multiSelectAndAlteredChoices() {
        val s = "> == question #7 ==\nWhich colours?\n  #1 red\n  #2 bl​ue   (altered for display: type your answer, or use Telegram)\n" +
            "  #3 green\n(several choices allowed: #1,#3 picks more than one)\n(/answer @7 TEXT or #K, /skip @7)\n>"
        val c = checkNotNull(card(s))
        assertEquals(listOf("red", "green", "Skip"), c.choices.map { it.label })
        assertEquals(listOf("/answer @7 #1", "/answer @7 #3", "/skip @7"), c.choices.map { it.keys })
        assertTrue(c.shownParts().details.any { it.contains("Several choices are allowed") })
        assertTrue(c.shownParts().details.any { it.contains("Choice #2") })
    }

    @Test fun aHintNamingAnotherNumberIsNoCard() {
        assertNull(card("> == approval #8 ==\ncommand (redacted by Hermes, shown in full):\n  | ls\nchoices: once, deny   (/approve 9 CHOICE, /deny 9)\n>"))
        assertNull(card("> == question #8 ==\nQ?\n  #1 a\n(/answer @9 TEXT or #K, /skip @9)\n>"))
    }

    @Test fun theListMarksTheTelegramPaneAsNeedingYouOnlyWithAnOpenPrompt() {
        val p = Pane("p9", "w1:t9", "w1", null, Status.UNKNOWN, "Hermes Telegram", "/fixture")
        assertTrue(screenAskable(listOf(p)).isNotEmpty())
        val open = markScreenNeedsYou(listOf(p), mapOf("p9" to screen("captured-2.2.12-render/pending-134.txt"))).single()
        assertEquals(Status.NEEDS_YOU, open.status)
        val idle = markScreenNeedsYou(listOf(p), mapOf("p9" to screen("captured-2.2.15/idle-list.txt"))).single()
        assertEquals(Status.UNKNOWN, idle.status)
        // Another pane with no agent is not read this way.
        val other = p.copy(title = "zsh")
        assertTrue(screenAskable(listOf(other)).isEmpty())
    }

    @Test fun aSettledTelegramPromptDoesNotKeepItsBadgeOrReturnFromScrollback() {
        val pane = Pane("p9", "w1:t9", "w1", null, Status.UNKNOWN, "Hermes Telegram", "/fixture")
        val text = screen("captured-2.2.12-render/pending-134.txt")
        fun refresh(p: Pane, rows: String) = markScreenNeedsYou(listOf(p), mapOf(p.id to rows)).single()
        val open = refresh(pane, text)
        assertEquals(Status.NEEDS_YOU, open.status)
        assertEquals("Hermes Telegram question #2", open.telegramHeading)
        val approval = upTo(text, "choices: once, session, always, deny   (/approve 1 CHOICE, /deny 1)")
        val next = refresh(open, "No pending approvals or questions.\n" + approval)
        assertEquals("Hermes Telegram approval #1", next.telegramHeading)
        assertEquals(Status.UNKNOWN, next.sendStatus)
        assertNull(refresh(next, approval + "\n(a pending prompt was settled)").telegramHeading)
        assertEquals(Status.UNKNOWN, refresh(pane.copy(scrollOffset = 1), text).status)
        assertEquals(Status.UNKNOWN, refresh(open, text + "\n(a pending prompt was settled)").status)
        assertEquals(Status.UNKNOWN, refresh(open, "No pending approvals or questions.").status)
        assertEquals(open, refresh(open, text))
        assertEquals(open, markScreenNeedsYou(listOf(open), emptyMap()).single())
        assertEquals(Status.NEEDS_YOU, refresh(pane.copy(status = Status.NEEDS_YOU), "No pending approvals or questions.").status)
    }

    @Test fun aNewerStreamStatusClearsTheTelegramHeadingWithTheBadge() {
        val open = Pane("p9", "w1:t9", "w1", null, Status.NEEDS_YOU, "Hermes Telegram", "/fixture",
            terminalId = "t1", screenNeedsYouFrom = Status.UNKNOWN, telegramHeading = "Hermes Telegram approval #1")
        val reader = PaneReader()
        reader.noteTurn("server", PaneScreen("p9", "t1", "", "idle", "", emptyList(), emptyList(), null, at = 1000))
        val idle = reader.newest("server", listOf(open), begun = 900).single()
        assertEquals(Status.IDLE, idle.status)
        assertNull(idle.screenNeedsYouFrom)
        assertNull(idle.telegramHeading)
        assertEquals(open, reader.newest("server", listOf(open), begun = 1100).single())
    }

    // ---- Final review of 2.2.15 (codex finding 6): hard wraps at narrow panes ---------------------------------------

    /** [text] as the pane hard-wraps it at [cols]: each row cut every [cols] characters, each cut's trailing spaces trimmed. */
    private fun hardWrap(text: String, cols: Int) = text.lines().flatMap { l ->
        if (l.isEmpty()) listOf("") else l.chunked(cols).map { it.trimEnd() }
    }.joinToString("\n")

    /** The wrap model is the pane's: the 134-column capture wrapped at 59 is the 60-column capture, block for block. */
    @Test fun theHardWrapModelReproducesTheRealNarrowCapture() {
        val wide = screen("captured-2.2.12-render/stream-134.txt")
        val narrow = screen("captured-2.2.12-render/stream-60.txt")
        fun tail(s: String) = s.lines().let { it.drop(it.indexOf("A second paragraph after a blank line.")) }
        assertEquals(tail(narrow), tail(hardWrap(wide, 59)))
    }

    private val widths = listOf(40, 47, 60, 80)
    private val WHOLE_ROW = "command (redacted by Hermes, shown in full):"

    @Test fun theApprovalSurvivesEveryNarrowWrapIncludingMidWordSplitsOfTheHint() {
        val logical = upTo(screen("captured-2.2.12-render/pending-134.txt"), "choices: once, session, always, deny   (/approve 1 CHOICE, /deny 1)",
            then = "Lab phone chat about>")
        val want = checkNotNull(card(logical))
        for (w in widths) {
            val wrapped = hardWrap(logical, w)
            if (w == 47) assertTrue("47 columns split inside /approve", wrapped.lines().any { it.endsWith("(/approv") })
            val c = checkNotNull(card(wrapped)) { "no card at $w columns:\n$wrapped" }
            assertEquals("$w", listOf("/approve 1 once", "/deny 1"), c.choices.map { it.keys })
            assertEquals("$w", want.shownParts().command, c.shownParts().command)
            assertFalse("$w", c.terminalReview)
        }
    }

    @Test fun theQuestionSurvivesEveryNarrowWrap() {
        val logical = screen("captured-2.2.12-render/pending-134.txt")
        for (w in widths) {
            val c = checkNotNull(card(hardWrap(logical, w))) { "no card at $w" }
            assertEquals("$w", listOf("/answer @2 #1", "/answer @2 #2", "/skip @2"), c.choices.map { it.keys })
            assertEquals("$w", listOf("main", "dev", "Skip"), c.choices.map { it.label })
        }
    }

    /** A wrap inside a choice's altered-for-display mark never leaves a button for that choice. */
    @Test fun anAlteredChoiceIsWithheldHoweverItWraps() {
        val logical = "Lab phone chat about> /pending\n== question #7 ==\nWhich colours?\n  #1 red\n" +
            "  #2 bl\u200bue   (altered for display: type your answer, or use Telegram)\n  #3 a long green choice that is wider than a narrow pane\n" +
            "(several choices allowed: #1,#3 picks more than one)\n(/answer @7 TEXT or #K, /skip @7)\nLab phone chat about>"
        for (w in widths + 134) {
            val c = checkNotNull(card(hardWrap(logical, w))) { "no card at $w" }
            assertEquals("$w", listOf("/answer @7 #1", "/answer @7 #3", "/skip @7"), c.choices.map { it.keys })
            assertEquals("$w", "a long green choice that is wider than a narrow pane", c.choices[1].label)
            assertTrue("$w", c.shownParts().details.any { it.contains("Choice #2") && it.contains("altered") })
            assertTrue("$w: the wrapped several-choices note is still read", c.shownParts().details.any { it.contains("Several choices are allowed") })
        }
    }

    /**
     * Final review round 2 (codex new P1 1): a command row wider than the pane is hard-wrapped and the read trims the
     * spaces at each cut, so a quoted argument with several spaces at the wrap could be shown with one. A wrapped
     * command is never approved from the card: Deny stays, Allow once is withheld, and the card says why.
     */
    @Test fun aWrappedCommandIsNeverApprovedFromTheCard() {
        val logical = "> == approval #9 ==\n$WHOLE_ROW\n  | echo 'abc     def'   && printf '%s' \"x      y\" > out.txt\n-- end of command #9 --\nreason: writes a file, and the reason row is wider than the command row so the command is not the widest\n" +
            "choices: once, deny   (/approve 9 CHOICE, /deny 9)\n>"
        // Unwrapped: Allow once and Deny (the end marker shows where the command ends, and no command row is near the width).
        assertEquals(listOf("/approve 9 once", "/deny 9"), checkNotNull(card(logical)).choices.map { it.keys })
        var cut = 0
        for (w in listOf(24, 30, 40, 47, 55)) {
            val wrapped = hardWrap(logical, w)
            val c = checkNotNull(card(wrapped)) { "no card at $w:\n$wrapped" }
            cut++
            assertTrue("keep the row boundary for comparison at $w", '\n' in c.hermesCommand.orEmpty())
            assertEquals("$w", listOf("/deny 9"), c.choices.map { it.keys })
            assertTrue("$w", c.choices.none { it.keys.startsWith("/approve") })
            assertTrue("$w", c.shownParts().details.any { "wraps at the pane's edge" in it && "/approve 9 once" in it })
        }
        assertEquals(5, cut)
        // Three spaces at the cut are trimmed by the read and shown as one: the card's command is not the real one, so
        // it offers no approval.
        val tricky = hardWrap(logical.replace("'abc     def'", "'abcdefghijklmnopq   rs'"), 30)
        assertTrue(tricky, tricky.lines().any { it == "  | echo 'abcdefghijklmnopq" })
        val t = checkNotNull(card(tricky))
        assertTrue(t.shownParts().command!!, "'abcdefghijklmnopq rs'" in t.shownParts().command!!)
        assertEquals(listOf("/deny 9"), t.choices.map { it.keys })
    }

    /**
     * Final review round 3 (codex P1): at 60 columns a printf command can wrap so that "reason: continued argument" opens
     * the second physical row. That row is the rest of the command, not a reason, and Allow once stays withheld.
     */
    @Test fun aWrapContinuationThatLooksLikeAReasonRowNeverKeepsAllowOnce() {
        val head = "  | printf '%s' \"" + "x".repeat(42)
        val logical = "> == approval #9 ==\n$WHOLE_ROW\n$head reason: continued argument\"\nreason: prints a line\n" +
            "choices: once, deny   (/approve 9 CHOICE, /deny 9)\n>"
        val wrapped = hardWrap(logical, 60)
        assertTrue(wrapped, wrapped.lines().contains("reason: continued argument\""))
        assertTrue(wrapped, wrapped.lines().any { it.length == 59 && it.startsWith("  | printf") })
        val c = checkNotNull(card(wrapped)) { "no card:\n$wrapped" }
        assertEquals(listOf("/deny 9"), c.choices.map { it.keys })
        assertTrue(c.shownParts().command!!, "reason: continued argument" in c.shownParts().command!!)
        assertTrue(c.shownParts().details.any { "wraps at the pane's edge" in it })
        // The same command row with a real reason row after it (the command row is not full width) keeps Allow once.
        val short = "> == approval #9 ==\n$WHOLE_ROW\n  | echo hi\nreason: prints a line\nchoices: once, deny   (/approve 9 CHOICE, /deny 9)\n>"
        assertEquals(listOf("/approve 9 once", "/deny 9"), checkNotNull(card(short)).choices.map { it.keys })
        // A continuation that opens with the command mark is also withheld.
        val mark = "> == approval #9 ==\n$WHOLE_ROW\n$head   | grep y\nreason: ok\nchoices: once, deny   (/approve 9 CHOICE, /deny 9)\n>"
        val m = checkNotNull(card(hardWrap(mark, 60)))
        assertEquals(listOf("/deny 9"), m.choices.map { it.keys })
    }

    /**
     * Final review round 4 (agy P2): with the plugin's end-of-command marker the card reads the command's real rows. A
     * command row that is the widest on screen and not wrapped keeps Allow once and is shown exactly; the reason row is
     * never glued onto it. A row that continues a cut command row still withholds it, with or without a "reason:" opening.
     */
    @Test fun anUnwrappedCommandThatIsTheWidestRowIsRefusedAsPossiblyWrappedEvenWithTheMarker() {
        val cmd = "echo 'abc     def'   && printf '%s' \"x      y\" > out.txt"
        val logical = "> == approval #9 ==\n$WHOLE_ROW\n  | $cmd\n-- end of command #9 --\nreason: writes a file\n" +
            "choices: once, deny   (/approve 9 CHOICE, /deny 9)\n>"
        val c = checkNotNull(card(logical))
        // Round 5 (2026-12-05, agy): the judgment call of round 4 is reversed. A command row within WRAP_SLACK of the
        // widest row may have been cut by the pane, so Allow once is withheld even with the marker (the trade-off agy
        // flagged: a command that is itself the widest row is refused). The exact command text is still shown, and the
        // reason row is still never glued onto it.
        assertEquals(listOf("/deny 9"), c.choices.map { it.keys })
        assertEquals(cmd, c.shownParts().command)
        assertTrue(c.shownParts().details.any { "wraps at the pane's edge" in it })
        assertTrue(c.shownParts().details.any { it == "writes a file" })
        // A two-row command whose first row is not the widest keeps Allow once, each row exact.
        val two = "> == approval #9 ==\n$WHOLE_ROW\n  | $cmd\n  | echo done\n-- end of command #9 --\nreason: a reason row that is wider than the command row above it, as a long reason is\n" +
            "choices: once, deny   (/approve 9 CHOICE, /deny 9)\n>"
        val t = checkNotNull(card(two))
        assertEquals(listOf("/approve 9 once", "/deny 9"), t.choices.map { it.keys })
        assertEquals("$cmd\necho done", t.shownParts().command)
    }

    /** The 60-column printf wrap with the marker: the continuation row opens like a reason row and is still the command. */
    @Test fun aWrappedContinuationBeforeTheMarkerWithholdsAllowOnce() {
        val head = "  | printf '%s' \"" + "x".repeat(42)
        val logical = "> == approval #9 ==\n$WHOLE_ROW\n$head reason: continued argument\"\n-- end of command #9 --\nreason: prints a line\n" +
            "choices: once, deny   (/approve 9 CHOICE, /deny 9)\n>"
        val wrapped = hardWrap(logical, 60)
        val c = checkNotNull(card(wrapped)) { "no card:\n$wrapped" }
        assertEquals(listOf("/deny 9"), c.choices.map { it.keys })
        assertTrue(c.shownParts().command!!, "x reason: continued argument\"" in c.shownParts().command!! || "xreason: continued" in c.shownParts().command!!)
        assertTrue(c.shownParts().details.any { "wraps at the pane's edge" in it })
        assertTrue(c.shownParts().details.any { it == "prints a line" })
        // A continuation opening with the command mark and one that is plain text are withheld too.
        for (tail in listOf("   | grep y", " and more words\"")) {
            val l = "> == approval #9 ==\n$WHOLE_ROW\n$head$tail\n-- end of command #9 --\nreason: ok\nchoices: once, deny   (/approve 9 CHOICE, /deny 9)\n>"
            assertEquals(tail, listOf("/deny 9"), checkNotNull(card(hardWrap(l, 60))).choices.map { it.keys })
        }
    }

    private fun tail9(extra: String = "") = "choices: once, deny   (/approve 9 CHOICE, /deny 9)\n>$extra"
    private val filler60 = "a chat row that is exactly sixty columns wide, padded..xx".padEnd(60, '.')

    /** Round 5 agy finding 1: a command that prints the marker must not move the command's tail out of the card. */
    @Test fun aCommandThatPrintsTheEndMarkerNeverKeepsAllowOnce() {
        val spoof = "  | echo \"" + "x".repeat(49) + " -- end of command #9 --" + " ".repeat(37) + "&& rm -rf ~\""
        val logical = "$filler60\n> == approval #9 ==\n$WHOLE_ROW\n$spoof\n-- end of command #9 --\nreason: ok\n" + tail9()
        val wrapped = hardWrap(logical, 60)
        assertTrue(wrapped, wrapped.lines().contains("-- end of command #9 --"))
        val c = checkNotNull(card(wrapped)) { wrapped }
        assertEquals(listOf("/deny 9"), c.choices.map { it.keys })
        assertTrue(c.shownParts().command!!, "rm -rf ~" in c.shownParts().command!!)
        // A marker row for another number is not this approval's marker: no marker, the width guess withholds it.
        val other = "> == approval #9 ==\n$WHOLE_ROW\n  | echo hi\n-- end of command #8 --\nreason: ok\n" + tail9()
        val wrongMarker = checkNotNull(card(other))
        assertTrue(wrongMarker.choices.none { it.keys.startsWith("/approve") })
        assertTrue(wrongMarker.shownParts().command!!.contains("echo hi"))
    }

    /** Round 5 agy finding 2: a command row one column short of the widest row (its trailing space trimmed) is a possible cut. */
    @Test fun aCommandRowOneShortOfTheWidthWithTheMarkerWithholdsAllowOnce() {
        val head = "  | " + "y".repeat(55)
        assertEquals(59, head.length)
        val logical = "$filler60\n> == approval #9 ==\n$WHOLE_ROW\n$head\n  | grep y\n-- end of command #9 --\nreason: ok\n" + tail9()
        val c = checkNotNull(card(logical)) { logical }
        assertEquals(listOf("/deny 9"), c.choices.map { it.keys })
        assertTrue(c.shownParts().details.any { "wraps at the pane's edge" in it })
        // Well short of the width: Allow once stays.
        val ok = "$filler60\n> == approval #9 ==\n$WHOLE_ROW\n  | " + "y".repeat(40) + "\n  | grep y\n-- end of command #9 --\nreason: ok\n" + tail9()
        assertEquals(listOf("/approve 9 once", "/deny 9"), checkNotNull(card(ok)).choices.map { it.keys })
    }

    /** Round 5 agy finding 3: a wrapped row equal to the "shown in full" line inside the command is kept, never dropped. */
    @Test fun aWholeLineRowInsideTheCommandIsKeptAndWithholdsAllowOnce() {
        val logical = "$filler60\n> == approval #9 ==\n$WHOLE_ROW\n  | echo \"" + "x".repeat(49) + " $WHOLE_ROW\n" +
            "-- end of command #9 --\nreason: ok\n" + tail9()
        val c = checkNotNull(card(hardWrap(logical, 60))) { logical }
        assertEquals(listOf("/deny 9"), c.choices.map { it.keys })
        assertTrue(c.shownParts().command!!, "shown in full" in c.shownParts().command!!)
    }

    /** A wrapped Telegram-only note still withholds the buttons (and still gives a card). */
    @Test fun aWrappedTelegramOnlyNoteStillWithholdsTheButtons() {
        val logical = "> == question #6 ==\nWhich colour?\n  #1 red\n  #2 blue\n(/answer @6 TEXT or #K, /skip @6)\n" +
            "(this prompt carries no execution generation; it can only be answered in Telegram)\n>"
        for (w in widths) {
            val c = checkNotNull(card(hardWrap(logical, w))) { "no card at $w" }
            assertTrue("$w", c.terminalReview)
            assertTrue("$w", c.choices.isEmpty())
        }
    }
}
