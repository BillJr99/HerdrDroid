package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.1.0: a draft in the pane's input box, shown in the chat with Send draft and Clear draft. */
class PaneDraftTest {
    private val e = "\u001B"
    private val rule = "─".repeat(60)

    private fun claude(vararg rows: String, footer: String = "  ? for shortcuts") =
        (listOf("● Done.", "", rule) + rows + listOf(rule, footer)).joinToString("\n")

    private fun hermes(vararg rows: String) =
        (listOf("  ┊ review done", rule) + rows + listOf(rule, " ☤ gpt-6.1-sol · 295K/500K")).joinToString("\n")

    private fun vibe(vararg rows: String) =
        (listOf("$e[0m" + "─".repeat(48)) + rows.mapIndexed { i, r -> if (i == 0) "> $r" else r } +
            listOf("─".repeat(48), "usage ██░░░░░░░░ · ~0% · /fixture")).joinToString("\n")

    private fun codex(vararg rows: String) =
        (listOf("• Ran the tests.", "") + rows + listOf("", "  GPT-6.1-Sol default · ~/agents/codex", "  ← for agents · ? for shortcuts")).joinToString("\n")

    // ---- Reading the draft ------------------------------------------------------------------

    @Test fun `claude drafts of one and several lines`() {
        assertEquals(ComposerDraft("fix the build", true), composerDraftOf(claude("❯ fix the build"), "claude"))
        val many = claude("❯ Please look at the failing test", "  and then run the whole suite", "    with --verbose", "", "  thanks")
        assertEquals(ComposerDraft("Please look at the failing test\nand then run the whole suite\n  with --verbose\n\nthanks", true),
            composerDraftOf(many, "claude"))
        // Six rows: the one-row reader can't place it, the draft reader takes all of it.
        val six = claude("❯ one", "  two", "  three", "  four", "  five", "  six")
        assertNull(inputLineOf(six, "claude"))
        assertEquals("one\ntwo\nthree\nfour\nfive\nsix", composerDraftOf(six, "claude")?.text)
    }

    @Test fun `claude empty box placeholders and queued hints are no draft`() {
        assertNull(composerDraftOf(claude("❯ "), "claude"))
        assertNull(composerDraftOf(claude("❯ Press up to edit queued messages"), "claude"))
        assertNull(composerDraftOf(claude("$e[0m$e[38;2;153;153;153m❯ $e[0m$e[2mTry \"refactor the parser\"$e[0m"), "claude"))
        // Typed text in normal type is a draft, styled or not.
        assertEquals("half typed", composerDraftOf(claude("$e[0m$e[38;2;153;153;153m❯ $e[0mhalf typed$e[0m"), "claude")?.text)
        // A quoted line in the output above an empty box is not a draft.
        assertNull(composerDraftOf("> an earlier message\n● reply\n$rule\n❯ \n$rule\n  ? for shortcuts", "claude"))
    }

    @Test fun `hermes drafts keep their continuation rows from column zero`() {
        assertEquals(ComposerDraft("check the cron", true), composerDraftOf(hermes("❯ check the cron"), "hermes"))
        val multi = hermes("❯ Please draft the reply to Bill's note", "about the vault push, then", "", "list what is left.")
        assertEquals(ComposerDraft("Please draft the reply to Bill's note\nabout the vault push, then\n\nlist what is left.", true),
            composerDraftOf(multi, "hermes"))
        // Its gold italic example prompt is a placeholder.
        assertNull(composerDraftOf(hermes("$e[0m$e[38;5;230m❯ $e[0m$e[3m$e[38;5;136mFind and fix a failing test$e[0m"), "hermes"))
        assertNull(composerDraftOf(hermes("❯ "), "hermes"))
    }

    @Test fun `codex drafts run to the blank row above its footer`() {
        assertEquals(ComposerDraft("fix the build", true), composerDraftOf(codex("› fix the build"), "codex"))
        assertEquals(ComposerDraft("line one\nline two\n\nline four", true),
            composerDraftOf(codex("› line one", "  line two", "", "  line four"), "codex"))
        assertNull(composerDraftOf(codex("$e[0m$e[1m› $e[0m$e[2mExplain this codebase$e[0m"), "codex"))
        assertNull(composerDraftOf(codex("› Ask Codex to do anything"), "codex"))
        // No blank row between the box and the footer: the end can't be seen, so it is shown but not acted on.
        val tight = "• Ran.\n\n› fix it\n  GPT-6.1-Sol default · ~/agents/codex\n  ← for agents · ? for shortcuts"
        assertEquals(ComposerDraft("fix it", false), composerDraftOf(tight, "codex"))
    }

    @Test fun `codex empty box with styled footer and viewport padding is no draft`() {
        val pad = " ".repeat(140)
        fun screen(text: String, faint: Boolean) = listOf(
            "• Waiting for background terminal (34s • esc to interrupt) · 2 background terminals running",
            "",
            "$e[0m$e[48;2;41;41;41m$pad$e[0m",
            "$e[0m$e[1m$e[48;2;41;41;41m›$e[0m$e[48;2;41;41;41m $e[0m" +
                (if (faint) "$e[2m$e[48;2;41;41;41m$text$e[0m" else "$e[48;2;41;41;41m$text$e[0m") +
                "$e[48;2;41;41;41m$pad$e[0m",
            "$e[0m$e[48;2;41;41;41m$pad$e[0m",
            "  $e[0m$e[38;2;246;226;183mGPT-6.2-Sol default$e[0m$e[38;2;127;127;127m · $e[0m$e[38;2;171;223;167m~/work$e[0m$e[38;2;127;127;127m · $e[0m$e[38;2;137;180;250mSession title$e[0m",
            "  $e[0m$e[1m$e[38;2;204;204;204m←$e[0m$e[38;2;127;127;127m for agents · $e[0m$e[1m$e[38;2;204;204;204m?$e[0m$e[38;2;127;127;127m for shortcuts$e[0m",
            "",
            "",
        ).joinToString("\n")
        assertNull(composerDraftOf(screen("Ask Codex to do anything", faint = true), "codex"))
        assertEquals(ComposerDraft("fix the build", true), composerDraftOf(screen("fix the build", faint = false), "codex"))
        // Plain (unstyled) "tab to queue message" is user text, not a native footer; bold "tab" is the footer.
        val plainTab = listOf(
            "• Working (12s • esc to interrupt)",
            "",
            "› Follow-up fixture text",
            "",
            "  tab to queue message",
            "",
        ).joinToString("\n")
        assertEquals("Follow-up fixture text\n\ntab to queue message", composerDraftOf(plainTab, "codex")?.text)
        val styledTab = listOf(
            "• Working (12s • esc to interrupt)",
            "",
            "› Follow-up fixture text",
            "",
            "  $e[1mtab$e[0m to queue message",
            "",
        ).joinToString("\n")
        assertEquals("Follow-up fixture text", composerDraftOf(styledTab, "codex")?.text)
    }

    @Test fun `framed boxes are read to their bottom edge`() {
        val grok = "out\n╭$rule╮\n│ ❯ hello there        │\n│   second line        │\n╰$rule╯\n  Shift+Tab:mode"
        assertEquals(ComposerDraft("hello there\nsecond line", true), composerDraftOf(grok, "grok"))
    }

    @Test fun `rule-like rows typed in a draft are text, not the box's edge`() {
        val plan = claude("❯ Plan:", "  ----", "  rm the old backups")
        assertEquals(ComposerDraft("Plan:\n----\nrm the old backups", true), composerDraftOf(plan, "claude"))
        val quote = hermes("❯ intro", "----", "> quote")
        assertEquals(ComposerDraft("intro\n----\n> quote", true), composerDraftOf(quote, "hermes"))
        // A shorter box-drawing line inside the draft is not the closing rule either.
        val short = hermes("❯ intro", "─".repeat(30), "more")
        assertEquals("intro\n${"─".repeat(30)}\nmore", composerDraftOf(short, "hermes")?.text)
        // A full-width rule further down is not the box's edge when more than a footer follows it.
        val tall = (listOf(rule, "❯ old", rule) + List(8) { "  output $it" } + listOf(rule, "❯ ", rule, "  ? for shortcuts")).joinToString("\n")
        assertNull(composerDraftOf(tall, "claude"))
    }

    @Test fun `a typed line of dashes as wide as the box makes the end unknown`() {
        val dashes = "─".repeat(60)
        val boxed = hermes("❯ Please ship it", dashes, "now")
        assertEquals(ComposerDraft("Please ship it\n$dashes\nnow", false), composerDraftOf(boxed, "hermes"))
        assertEquals(false, composerDraftOf(claude("❯ Please ship it", dashes, "  now"), "claude")?.bounded)
        // The same in a frame whose top edge is short: a full-width divider inside it.
        val top = "╭" + "─".repeat(10) + "╮"
        val framed = "out\n$top\n│ ❯ Please ship it   │\n├${"─".repeat(60)}┤\n│   now              │\n╰${"─".repeat(60)}╯\n  Shift+Tab:mode"
        assertEquals(false, composerDraftOf(framed, "grok")?.bounded)
        // One rule of that width, the box's own: as before.
        assertEquals(ComposerDraft("Please ship it\nnow", true), composerDraftOf(hermes("❯ Please ship it", "now"), "hermes"))
        val plainFrame = "out\n$top\n│ ❯ Please ship it   │\n│   now              │\n╰${"─".repeat(60)}╯\n  Shift+Tab:mode"
        assertEquals(ComposerDraft("Please ship it\nnow", true), composerDraftOf(plainFrame, "grok"))
    }

    @Test fun `unboxed prompt rows need the glyph at column zero and a clear row above`() {
        assertEquals(ComposerDraft("first\n> quoted", true), composerDraftOf(codex("› first", "  > quoted"), "codex"))
        // Text right above the prompt row: it may be part of the output, so it is shown but not acted on.
        val joined = "• Ran the tests.\n› quoted from the agent\n\n  GPT-6.1-Sol default · ~/agents/codex"
        assertEquals(false, composerDraftOf(joined, "codex")?.bounded)
        assertNull(composerDraftOf("output\n  > indented quote\n", "kiro"))
    }

    @Test fun `a ghost suggestion after the typed text is left out`() {
        assertEquals("fix the", composerDraftOf(claude("$e[0m$e[38;2;153;153;153m❯ $e[0mfix the$e[2m failing test$e[0m"), "claude")?.text)
        assertEquals("check the cron", composerDraftOf(hermes("$e[0m❯ $e[0mcheck$e[3m$e[38;5;136m the cron$e[0m"), "hermes")?.text)
    }

    @Test fun `a tap on Send waits where Enter could pick a command or the agent is busy`() {
        fun block(text: String, status: Status = Status.IDLE, menu: Boolean = false) =
            draftSendBlock(ComposerDraft(text, true, menu), status, "Claude")
        assertNull(block("fix the build"))
        assertNull(block("fix the build", Status.DONE))
        // 2.3.6: the note says why a tap waits, not why Send is grey.
        for (t in listOf("/cl", "/clear", "!ls", "look at @src", "open /tmp")) assertTrue(t, block(t)!!.contains("Sending waits"))
        assertTrue(block("fix it", menu = true)!!.contains("Sending waits"))
        assertTrue(block("fix it", Status.WORKING)!!.contains("waits until Claude is idle"))
        // A command list under the box marks the draft.
        val menu = claude("❯ /c", footer = "  /clear              Clear conversation history\n  /compact            Compact the conversation")
        assertEquals(true, composerDraftOf(menu, "claude")?.menu)
        assertEquals(false, composerDraftOf(claude("❯ fix it"), "claude")?.menu)
    }

    // ---- Send and Clear ---------------------------------------------------------------------

    private val shown = Pane("w2:p1", "w2:t1", "w2", "hermes", Status.IDLE, "Hermes", "/home/u", scrollOffset = 0,
        terminalId = "term-1", sessionId = "s-1")

    /** The pane's screen is [screens] indexed by how many writes have gone. */
    private class Host(var pane: Pane?, var screens: List<String>) : PaneDraftAction.Port {
        val writes = mutableListOf<List<String>>()
        var reads = 0
        override suspend fun pane(id: String) = pane
        override suspend fun viewport(id: String): String { reads++; return screens[minOf(writes.size, screens.size - 1)] }
        private fun recordKeys(keys: List<String>, permit: WritePermit) {
            permit.admit()
            writes += keys
        }
        override suspend fun checkedKeys(id: String, keys: List<String>, viewport: String, permit: WritePermit): Boolean {
            recordKeys(keys, permit)
            return true
        }
        override suspend fun pause(ms: Long) {}
    }

    private val draftText = "Please draft the reply\nabout the vault push"
    private val draftScreen = hermes("❯ Please draft the reply", "about the vault push")
    private val emptyScreen = hermes("❯ ")
    private fun action() = PaneDraftAction(PaneDispatch(), WriteGate())

    @Test fun `send presses Enter once and reports sent only when the box is seen empty`() = runBlocking {
        val host = Host(shown, listOf(draftScreen, emptyScreen))
        assertEquals(PaneDraftAction.Outcome.SENT, action().send("srv", shown, draftText, { true }, host))
        assertEquals(listOf(listOf("enter")), host.writes)
    }

    @Test fun `send with no confirmed empty box is uncertain and never retried`() = runBlocking {
        val host = Host(shown, listOf(draftScreen))
        assertEquals(PaneDraftAction.Outcome.UNCERTAIN, action().send("srv", shown, draftText, { true }, host))
        assertEquals(listOf(listOf("enter")), host.writes)
    }

    @Test fun `send refuses a slash command, a command list or a busy agent without typing`() = runBlocking {
        for ((pane, screen, text) in listOf(
            Triple(shown, hermes("❯ /clear"), "/clear"),
            Triple(shown, hermes("❯ look at @src"), "look at @src"),
            Triple(shown.copy(status = Status.WORKING), draftScreen, draftText),
        )) {
            val host = Host(pane, listOf(screen, emptyScreen))
            assertEquals(text, PaneDraftAction.Outcome.NOT_SENDABLE, action().send("srv", shown, text, { true }, host))
            assertTrue(host.writes.isEmpty())
        }
    }

    @Test fun `send is refused when the draft or the occupant changed`() = runBlocking {
        val changed = Host(shown, listOf(hermes("❯ Please draft the reply", "about the vault push, and more")))
        assertEquals(PaneDraftAction.Outcome.CHANGED, action().send("srv", shown, draftText, { true }, changed))
        assertTrue(changed.writes.isEmpty())

        val gone = Host(shown, listOf(emptyScreen))
        assertEquals(PaneDraftAction.Outcome.CHANGED, action().send("srv", shown, draftText, { true }, gone))
        assertTrue(gone.writes.isEmpty())

        // 2.2.15 (the user: "a made up blocker"): the same agent in the same terminal with a new session or folder is the same
        // occupant; the draft's own words are what is checked. Another agent is still refused. Integration of 2.2.15: one
        // rule with the refusal policy's A-guard (2), so a restarted terminal of the same agent is the same occupant too.
        for (same in listOf(shown.copy(sessionId = "s-2"), shown.copy(cwd = "/elsewhere"), shown.copy(terminalId = "term-2"))) {
            val host = Host(same, listOf(draftScreen, emptyScreen))
            assertEquals(PaneDraftAction.Outcome.SENT, action().send("srv", shown, draftText, { true }, host))
        }
        for (other in listOf(shown.copy(agent = "claude"),
                shown.copy(status = Status.NEEDS_YOU), shown.copy(scrollOffset = 3), null)) {
            val host = Host(other, listOf(draftScreen, emptyScreen))
            assertEquals(PaneDraftAction.Outcome.REFUSED, action().send("srv", shown, draftText, { true }, host))
            assertTrue(host.writes.isEmpty())
        }
        // A question on screen, or a draft whose end can't be seen.
        val question = Host(shown, listOf("Proceed?\n❯ 1. Yes\n  2. No"))
        assertEquals(PaneDraftAction.Outcome.REFUSED, action().send("srv", shown, draftText, { true }, question))
        val unbounded = Host(shown.copy(agent = "codex"), listOf("• Ran.\n\n› fix it\n  GPT default · ~/x\n  ← for agents"))
        assertEquals(PaneDraftAction.Outcome.REFUSED, action().send("srv", shown.copy(agent = "codex"), "fix it", { true }, unbounded))
        assertTrue(question.writes.isEmpty() && unbounded.writes.isEmpty())
    }

    @Test fun `a busy lane or a withdrawn permission refuses send`() = runBlocking {
        val dispatch = PaneDispatch()
        val release = checkNotNull(dispatch.tryAcquire("srv" to shown.id))
        val host = Host(shown, listOf(draftScreen, emptyScreen))
        assertEquals(PaneDraftAction.Outcome.REFUSED, PaneDraftAction(dispatch, WriteGate()).send("srv", shown, draftText, { true }, host))
        release()
        var allowed = true
        val late = object : PaneDraftAction.Port by host {
            override suspend fun viewport(id: String): String { allowed = false; return host.viewport(id) }
        }
        assertEquals(PaneDraftAction.Outcome.REFUSED, action().send("srv", shown, draftText, { allowed }, late))
        assertTrue(host.writes.isEmpty())
    }

    /**
     * A Hermes box over a real buffer: Backspace deletes from its end, [drop] keys of the first
     * write are lost on the way, and [extra] more characters than were sent vanish on the first one.
     */
    private inner class Buffer(var text: String, val drop: Int = 0, val extra: Int = 0, val live: Pane = shown) : PaneDraftAction.Port {
        val writes = mutableListOf<List<String>>()
        override suspend fun pane(id: String) = live
        override suspend fun viewport(id: String): String {
            val lines = text.split("\n")
            return hermes(*(listOf("❯ " + lines.first()) + lines.drop(1)).toTypedArray())
        }
        private fun recordKeys(keys: List<String>, permit: WritePermit) {
            permit.admit()
            writes += keys
            val n = keys.size - (if (writes.size == 1) drop else 0) + (if (writes.size == 1) extra else 0)
            text = text.dropLast(n.coerceAtMost(text.length))
        }
        override suspend fun checkedKeys(id: String, keys: List<String>, viewport: String, permit: WritePermit): Boolean {
            recordKeys(keys, permit)
            return true
        }
        override suspend fun pause(ms: Long) {}
    }

    // ---- Send on the card (2.2.32) -------------------------------------------------------------

    /** Screens in read order; a key moves to [after]'s next screen. */
    private class Live(var pane: Pane?, val before: List<String?>, val after: List<String>) : PaneDraftAction.Port {
        val keys = mutableListOf<String>()
        var reads = 0
        var turnDown = 0
        var paneLostAfterKey = false
        override suspend fun pane(id: String) = pane.takeUnless { paneLostAfterKey && keys.isNotEmpty() }
        override suspend fun viewport(id: String): String? =
            if (keys.isEmpty()) before[minOf(reads++, before.size - 1)] else after[minOf(keys.size, after.size) - 1]
        override suspend fun checkedKeys(id: String, keys: List<String>, viewport: String, permit: WritePermit): Boolean {
            if (turnDown-- > 0) return false
            permit.admit()
            this.keys += keys
            return true
        }
        override suspend fun pause(ms: Long) {}
    }

    private fun tap(live: Live, text: String = draftText, pane: Pane = shown, act: PaneDraftAction = action()) =
        runBlocking { act.sendOnTap("srv", pane, text, { true }, live) }

    @Test fun `a missing or settling read and a turned down key are read again`() {
        val live = Live(shown, listOf(null, "", "starting", draftScreen), listOf(emptyScreen)).apply { turnDown = 1 }
        assertEquals(PaneDraftAction.Outcome.SENT, tap(live))
        assertEquals(listOf("enter"), live.keys)
    }

    @Test fun `text that differs only by wrapping, spacing or cursor is sent`() {
        for (screen in listOf(
            hermes("❯ Please draft the", "reply about the vault push"),
            hermes("❯ Please draft the reply", "about the  vault push█"),
            hermes("❯ Please draft the reply", "about the vau", "lt push"),
        )) {
            val live = Live(shown, listOf(screen), listOf(emptyScreen))
            assertEquals(screen, PaneDraftAction.Outcome.SENT, tap(live))
        }
    }

    @Test fun `a typed ellipsis never stands for other text`() {
        for ((card, box) in listOf(
            "Please look at the failing build…" to "Please look at the failing build… then delete the release branch",
            "Please look at the failing build…" to "Please look at the failing build and delete the release branch",
            "Please look at the failing build and tell me why" to "Please look at the failing build…",
        )) {
            val live = Live(shown, listOf(hermes("❯ $box")), listOf(emptyScreen))
            assertEquals(box, PaneDraftAction.Outcome.CHANGED, tap(live, card))
            assertTrue(box, live.keys.isEmpty())
        }
    }

    private fun res(path: String): String =
        checkNotNull(javaClass.getResource(path)) { path }.readText().replace("\r", "")

    @Test fun `each agent's captured draft gets one Enter`() {
        for ((agent, capture) in listOf(
            "claude" to "/screens/claude/captured-2.1.329/composer-titled-list-typed.ansi",
            "codex" to "/screens/codex/live-2026-11-26-busy/draft.ansi",
            "pi" to "/screens/pi/live-2026-11-25-probe/pi-draft.ansi",
            "omp" to "/screens/omp/live-2026-11-25-probe/omp-draft.ansi",
            "muse" to "/screens/muse/live-2026-11-25-probe/muse-draft.ansi",
            "opencode" to "/screens/opencode/live-2026-11-25-probe/oc-draft.ansi",
        )) {
            val screen = res(capture)
            val pane = shown.copy(agent = agent, status = Status.IDLE)
            val live = Live(pane, listOf(screen), listOf(res("/screens/$agent/live-2026-11-30-empty/empty.ansi")))
            val act = action()
            val outcome = tap(live, checkNotNull(paneDraftOf(screen, agent)) { agent }.text, pane, act)
            assertEquals("$agent ${act.stopNote["srv" to pane.id]}", PaneDraftAction.Outcome.SENT, outcome)
            assertEquals(agent, listOf("enter"), live.keys)
        }
    }

    @Test fun `a Claude question held behind the draft doesn't stop the send, an open one does`() {
        val pane = shown.copy(agent = "claude", status = Status.IDLE)
        val empty = res("/screens/claude/live-2026-11-30-empty/empty.ansi")
        val boxed = claude("❯ Please draft the reply", footer = "  Send or clear your message to answer · ctrl+s to stash")
        val cue = claude("❯ Please draft the reply", footer = "  Claude has a question for you. It shows once you send or clear what you're typing.")
        for (screen in listOf(boxed, cue, res("/captures/hd2219/claude-screen-read/qtall-draft-94x28.visible.ansi"),
            res("/captures/hd2219/claude-screen-read/q4long-draft-typed-94x28.visible.ansi"))) {
            val live = Live(pane, listOf(screen), listOf(empty))
            val act = action()
            val outcome = tap(live, checkNotNull(paneDraftOf(screen, "claude")) { screen }.text, pane, act)
            assertEquals("${act.stopNote["srv" to pane.id]}\n$screen", PaneDraftAction.Outcome.SENT, outcome)
            assertEquals(listOf("enter"), live.keys)
        }
        val open = Live(pane, listOf("$boxed\n Do you want to proceed?\n ❯ 1. Yes\n   2. No\n Esc to cancel · Tab to amend"), listOf(empty))
        assertEquals(PaneDraftAction.Outcome.REFUSED, tap(open, "Please draft the reply", pane))
        assertTrue(open.keys.isEmpty())
    }

    @Test fun `a space taken out on its own row is another draft, before the first Enter and before the second`() {
        val edited = hermes("❯ Please draft thereply", "about the vault push")
        val before = Live(shown, listOf(edited), listOf(emptyScreen))
        assertEquals(PaneDraftAction.Outcome.CHANGED, tap(before))
        assertEquals(emptyList<String>(), before.keys)
        val after = Live(shown, listOf(draftScreen), listOf(edited))
        tap(after)
        assertEquals(listOf("enter"), after.keys)
        // Where one read has a row break, a space and none can't be told apart, so the draft is sent.
        assertTrue(sameShownDraft("Please draft the\nreply", "Please draft thereply"))
        assertTrue(sameShownDraft("Please  draft the reply", "Please draft the reply█"))
    }

    @Test fun `the uncertain words don't claim how many keys went`() {
        val said = draftOutcomeText(PaneDraftAction.Outcome.UNCERTAIN, "Grok", clear = false)
        assertTrue(said, "once" !in said && "pressed Enter" in said)
        val act = action()
        val live = object : PaneDraftAction.Port {
            override suspend fun pane(id: String) = shown.copy(agent = "grok")
            override suspend fun viewport(id: String) = grokSuggested
            override suspend fun checkedKeys(id: String, keys: List<String>, viewport: String, permit: WritePermit): Boolean {
                permit.admit()
                throw java.io.IOException("lost")
            }
            override suspend fun pause(ms: Long) {}
        }
        val outcome = runBlocking { act.sendOnTap("srv", shown.copy(agent = "grok"), grokText, { true }, live) }
        assertEquals(PaneDraftAction.Outcome.UNCERTAIN, outcome)
        assertTrue("Tab" in act.stopNote["srv" to shown.id].orEmpty())
    }

    private val grokText = "Don't stop. Write the five reviews and send the report."
    private fun grok(footer: String, text: String = grokText) =
        "  ╭" + "─".repeat(70) + "╮\n  │ ❯ " + text.padEnd(66) + "│\n  ╰" + "─".repeat(52) +
            " Grok 4.7 (high) ─╯\n\n  " + footer
    private val grokSuggested = grok("Tab/→:accept suggestion │ Shift+Tab:mode │ Ctrl+.:shortcuts")
    private val grokTyped = grok("Enter:send │ Shift+Enter/Alt+Enter:newline │ Ctrl+.:shortcuts")
    private val grokPane = shown.copy(agent = "grok")

    @Test fun `Grok's suggestion is accepted with Tab, seen as text, then sent with Enter`() {
        val live = Live(grokPane, listOf(grokSuggested), listOf(grokTyped, grok("Ctrl+.:shortcuts", "")))
        assertEquals(PaneDraftAction.Outcome.SENT, tap(live, grokText, grokPane))
        assertEquals(listOf("tab", "enter"), live.keys)
    }

    @Test fun `a suggestion that never becomes text gets no Enter`() {
        val act = action()
        val live = Live(grokPane, listOf(grokSuggested), listOf(grokSuggested))
        assertEquals(PaneDraftAction.Outcome.REFUSED, tap(live, grokText, grokPane, act))
        assertEquals(listOf("tab"), live.keys)
    }

    @Test fun `Enter goes once more only when the same text is still there`() {
        val once = Live(shown, listOf(draftScreen), listOf(draftScreen, emptyScreen))
        assertEquals(PaneDraftAction.Outcome.SENT, tap(once))
        assertEquals(listOf("enter", "enter"), once.keys)
        val never = Live(shown, listOf(draftScreen), listOf(draftScreen))
        assertEquals(PaneDraftAction.Outcome.UNCERTAIN, tap(never))
        assertEquals(listOf("enter", "enter"), never.keys)
        val other = Live(shown, listOf(draftScreen), listOf(hermes("❯ something new")))
        assertEquals(PaneDraftAction.Outcome.UNCERTAIN, tap(other))
        assertEquals(listOf("enter"), other.keys)
    }

    @Test fun `send stops with one plain sentence when sending would be wrong`() {
        for ((pane, screen, said) in listOf(
            Triple(shown.copy(agent = "claude"), draftScreen, "another agent is in this pane"),
            Triple(shown, "Proceed?\n❯ 1. Yes\n  2. No", "asking a question"),
            Triple(shown.copy(status = Status.NEEDS_YOU), draftScreen, "asking a question"),
            Triple(shown, emptyScreen, "input box is empty"),
            Triple(shown, hermes("❯ delete the branch"), "holds other text"),
        )) {
            val act = action()
            val live = Live(pane, listOf(screen), listOf(emptyScreen))
            val outcome = tap(live, act = act)
            val note = act.stopNote["srv" to shown.id].orEmpty()
            assertTrue("$outcome $note", note.startsWith("Not sent: ") && said in note && "verif" !in note)
            assertTrue(said, live.keys.isEmpty())
            assertTrue(note, "delete the branch" !in note)
            assertTrue("not tried again: $note", act.passing.isEmpty())
        }
    }

    @Test fun `a stop that passes by itself is marked so and types nothing`() {
        for ((pane, screen, said) in listOf(
            Triple(shown.copy(status = Status.WORKING), draftScreen, "is busy"),
            Triple(shown.copy(scrollOffset = 3), draftScreen, "scrolled back"),
            Triple(shown, "", "didn't answer"),
        )) {
            val act = action()
            val live = Live(pane, listOf(screen), listOf(emptyScreen))
            tap(live, act = act)
            assertTrue(said, said in act.stopNote["srv" to shown.id].orEmpty())
            assertEquals(setOf("srv" to shown.id), act.passing)
            assertTrue(live.keys.isEmpty())
        }
    }

    @Test fun `a reason seen twice stops the send even with other reads between`() {
        val question = "Proceed?\n❯ 1. Yes\n  2. No"
        val act = action()
        val live = Live(shown, listOf(question, draftScreen, question, draftScreen), listOf(emptyScreen)).apply { turnDown = 100 }
        assertEquals(PaneDraftAction.Outcome.REFUSED, tap(live, act = act))
        assertEquals(3, live.reads)
        assertTrue("asking a question" in act.stopNote["srv" to shown.id].orEmpty())
    }

    @Test fun `a reason seen only once is not named when the reads run out`() {
        val question = "Proceed?\n❯ 1. Yes\n  2. No"
        for (odd in listOf(question, emptyScreen)) {
            val act = action()
            val live = Live(shown, listOf(odd, ""), listOf(emptyScreen))
            assertEquals(PaneDraftAction.Outcome.REFUSED, tap(live, act = act))
            assertEquals(emptyList<String>(), live.keys)
            assertEquals("the pane didn't answer", act.stopNote["srv" to shown.id])
        }
    }

    @Test fun `no second Enter when a usage overlay appears or the pane can't be read`() {
        val agy = shown.copy(agent = "agy")
        val line = "─".repeat(60)
        val box = "$line\n> Please draft the reply\n$line"
        val overlay = "$box\n  Gemini Pro        ██████░░░░  62%\n  Resets in 4h 12m\n" +
            "  ↑/↓ Scroll · pgup/pgdown Page · ctrl+end Bottom · ctrl+home Top · esc Close"
        assertEquals("Please draft the reply", paneDraftOf(overlay, "agy")?.text)
        assertNotNull(dismissibleUsageFrame("agy", overlay))
        val covered = Live(agy, listOf(box), listOf(overlay))
        assertEquals(PaneDraftAction.Outcome.UNCERTAIN, tap(covered, "Please draft the reply", agy))
        assertEquals(listOf("enter"), covered.keys)
        val lost = Live(shown, listOf(draftScreen), listOf(draftScreen)).apply { paneLostAfterKey = true }
        assertEquals(PaneDraftAction.Outcome.UNCERTAIN, tap(lost))
        assertEquals(listOf("enter"), lost.keys)
    }

    @Test fun `the suggestion footer counts only right under the input box`() {
        assertTrue(harnessSuggestionShown(grokSuggested, "grok"))
        assertFalse(harnessSuggestionShown(grokTyped + "\n  The footer reads\n  Tab/→:accept suggestion", "grok"))
        assertFalse(harnessSuggestionShown("  The footer under the box\n  " + "─".repeat(40) + "\n  Tab/→:accept suggestion", "grok"))
    }

    @Test fun `clear probes with a few Backspaces, reads back, then sends the rest`() = runBlocking {
        val buffer = Buffer(draftText)
        assertEquals(PaneDraftAction.Outcome.CLEARED, action().clear("srv", shown, draftText, { true }, buffer))
        assertEquals(listOf(PaneDraftAction.CLEAR_PROBE, draftText.length - PaneDraftAction.CLEAR_PROBE), buffer.writes.map { it.size })
        assertTrue(buffer.writes.flatten().all { it == "backspace" })
        // A short draft: the probe is the whole of it.
        val short = Buffer("hi")
        assertEquals(PaneDraftAction.Outcome.CLEARED, action().clear("srv", shown, "hi", { true }, short))
        assertEquals(listOf(2), short.writes.map { it.size })
    }

    @Test fun `clear goes on after dropped keys but stops on anything else`() = runBlocking {
        // Three keys of the probe were lost: the rest is still a start of the draft, so it goes on.
        val dropped = Buffer(draftText, drop = 3)
        assertEquals(PaneDraftAction.Outcome.CLEARED, action().clear("srv", shown, draftText, { true }, dropped))
        assertEquals(listOf(8, draftText.length - 5), dropped.writes.map { it.size })

        // More went than was sent (text off screen, the cursor elsewhere): it stops after the probe.
        val more = Buffer(draftText, extra = 4)
        assertEquals(PaneDraftAction.Outcome.PARTIAL, action().clear("srv", shown, draftText, { true }, more))
        assertEquals(listOf(8), more.writes.map { it.size })

        // Seven of eight went: still the start of the draft, so the rest follows.
        val midText = Host(shown, listOf(draftScreen, hermes("❯ Please draft the reply", "about the vau"), emptyScreen))
        assertEquals(PaneDraftAction.Outcome.CLEARED, action().clear("srv", shown, draftText, { true }, midText))
        // The cursor was mid-text: what is left is not the start of what was shown.
        val cut = Host(shown, listOf(draftScreen, hermes("❯ ease draft the reply", "about the vault push")))
        assertEquals(PaneDraftAction.Outcome.PARTIAL, action().clear("srv", shown, draftText, { true }, cut))
        assertEquals(1, cut.writes.size)

        // Backspace that deletes nothing: one round, then it stops and says so.
        val stuck = Host(shown, listOf(draftScreen))
        assertEquals(PaneDraftAction.Outcome.PARTIAL, action().clear("srv", shown, draftText, { true }, stuck))
        assertEquals(listOf(8), stuck.writes.map { it.size })

        // Always a little shorter, never empty: at most MAX_CLEAR_ROUNDS writes.
        val long = "x".repeat(40)
        val slow = Host(shown, (0..20).map { hermes("❯ " + long.dropLast(it)) })
        assertEquals(PaneDraftAction.Outcome.PARTIAL, action().clear("srv", shown, long, { true }, slow))
        assertEquals(PaneDraftAction.MAX_CLEAR_ROUNDS, slow.writes.size)

        for (h in listOf(midText, cut, stuck, slow)) assertFalse("enter" in h.writes.flatten())
        for (b in listOf(dropped, more)) assertFalse("enter" in b.writes.flatten())
        assertTrue(listOf(cut, stuck, slow).all { h -> h.writes.all { it.size <= PaneDraftAction.MAX_KEYS_PER_ROUND } })
    }

    @Test fun `clear goes on when the probe ends at a space the screen doesn't show`() = runBlocking {
        // 2.1.1 acceptance D4: eight Backspaces leave "HD211 draft " and the box shows "HD211 draft".
        val text = "HD211 draft clear rc"
        val buffer = Buffer(text)
        assertEquals(PaneDraftAction.Outcome.CLEARED, action().clear("srv", shown, text, { true }, buffer))
        assertEquals(listOf(8, 12), buffer.writes.map { it.size })
        // Read back with the trailing space trimmed by the render, as on the emulator.
        val trimmed = Host(shown, listOf(hermes("❯ $text"), hermes("❯ HD211 draft"), emptyScreen))
        assertEquals(PaneDraftAction.Outcome.CLEARED, action().clear("srv", shown, text, { true }, trimmed))
        assertEquals(listOf(8, 12), trimmed.writes.map { it.size })
        // Several spaces at the cut: still never more Backspaces than the box can hold.
        val spaces = "fix it      clear"
        val wide = Host(shown, listOf(hermes("❯ $spaces"), hermes("❯ fix it"), emptyScreen))
        assertEquals(PaneDraftAction.Outcome.CLEARED, action().clear("srv", shown, spaces, { true }, wide))
        assertEquals(listOf(8, 9), wide.writes.map { it.size })
        // A cut past the space is more than was sent: it stops after the probe.
        val over = Host(shown, listOf(hermes("❯ $text"), hermes("❯ HD211 draf")))
        assertEquals(PaneDraftAction.Outcome.PARTIAL, action().clear("srv", shown, text, { true }, over))
        assertEquals(listOf(8), over.writes.map { it.size })
        // A remainder that isn't the start of the draft still stops it.
        val mid = Host(shown, listOf(hermes("❯ $text"), hermes("❯ D211 draft")))
        assertEquals(PaneDraftAction.Outcome.PARTIAL, action().clear("srv", shown, text, { true }, mid))
        for (h in listOf(trimmed, wide, over, mid)) assertFalse("enter" in h.writes.flatten())
        assertFalse("enter" in buffer.writes.flatten())
    }

    @Test fun `a suggestion list is not draft text and turns Send and Clear off`() = runBlocking {
        val screen = codex("› open @src", "  @src/App.kt", "  @src/main.kt")
        assertEquals(ComposerDraft("open @src", true, menu = true), composerDraftOf(screen, "codex"))
        val codexPane = shown.copy(agent = "codex")
        val host = Host(codexPane, listOf(screen, codex("› ")))
        assertEquals(PaneDraftAction.Outcome.NOT_SENDABLE, action().clear("srv", codexPane, "open @src", { true }, host))
        assertEquals(PaneDraftAction.Outcome.NOT_SENDABLE, action().send("srv", codexPane, "open @src", { true }, host))
        assertTrue(host.writes.isEmpty())
        assertTrue(draftOutcomeText(PaneDraftAction.Outcome.NOT_SENDABLE, "Codex", clear = true).startsWith("Not cleared"))
    }

    @Test fun `clear is refused without a known safe clear or for a changed occupant`() = runBlocking {
        // 2.2.8: pi's Backspace was checked live; an agent with no checked key (gemini) still gets no Clear.
        val pi = shown.copy(agent = "gemini")
        val unknown = Host(pi, listOf(draftScreen, emptyScreen))
        assertFalse(canClearDraft("gemini"))
        assertEquals(PaneDraftAction.Outcome.REFUSED, action().clear("srv", pi, draftText, { true }, unknown))
        assertTrue(unknown.writes.isEmpty())
        for (agent in listOf("claude", "codex", "hermes", "grok")) assertTrue(canClearDraft(agent))

        // 2.2.15: a new session or terminal of the same agent clears; another agent is refused.
        assertEquals(PaneDraftAction.Outcome.CLEARED,
            action().clear("srv", shown, draftText, { true }, Buffer(draftText, live = shown.copy(sessionId = "s-9"))))
        assertEquals(PaneDraftAction.Outcome.CLEARED,
            action().clear("srv", shown, draftText, { true }, Buffer(draftText, live = shown.copy(terminalId = "term-9"))))
        val replaced = Host(shown.copy(agent = "claude"), listOf(draftScreen, emptyScreen))
        assertEquals(PaneDraftAction.Outcome.REFUSED, action().clear("srv", shown, draftText, { true }, replaced))
        val changed = Host(shown, listOf(hermes("❯ something else")))
        assertEquals(PaneDraftAction.Outcome.CHANGED, action().clear("srv", shown, draftText, { true }, changed))
        assertTrue(replaced.writes.isEmpty() && changed.writes.isEmpty())
    }

    @Test fun `a relay to a pane with a draft names the draft`() {
        assertTrue(RelayResult.DRAFT.feedback.contains("draft"))
        assertTrue(draftOutcomeText(PaneDraftAction.Outcome.UNCERTAIN, "Hermes", clear = true).contains("Enter was not pressed"))
    }

    @Test fun `vibe clear removes a draft longer than the probe across rounds under raw NEEDS_YOU and stops on prefix mismatch`() = runBlocking {
        val vibePane = Pane("w2:p2", "w2:t2", "w2", "vibe", Status.NEEDS_YOU, "Vibe", "/home/u", scrollOffset = 0,
            terminalId = "term-2", sessionId = "s-2")
        val longDraft = "alpha beta gamma delta 25"
        assertEquals(25, longDraft.length)

        class VibeBuffer(var draftText: String, val tamperAfterFirst: String? = null) : PaneDraftAction.Port {
            val writes = mutableListOf<List<String>>()
            var screenOverride: String? = null
            override suspend fun pane(id: String) = vibePane
            override suspend fun viewport(id: String): String =
                screenOverride ?: vibe(*draftText.split("\n").toTypedArray())
            override suspend fun checkedKeys(id: String, keys: List<String>, viewport: String, permit: WritePermit): Boolean {
                permit.admit()
                writes += keys
                draftText = draftText.dropLast(keys.count { it == "backspace" }.coerceAtMost(draftText.length))
                if (writes.size == 1 && tamperAfterFirst != null) {
                    if ("\n" in tamperAfterFirst) screenOverride = tamperAfterFirst else draftText = tamperAfterFirst
                }
                return true
            }
            override suspend fun pause(ms: Long) {}
        }

        val multiBatch = VibeBuffer(longDraft)
        assertEquals(PaneDraftAction.Outcome.CLEARED, action().clear("srv", vibePane, longDraft, { true }, multiBatch))
        assertEquals(listOf(8, 17), multiBatch.writes.map { it.size })
        assertEquals("", multiBatch.draftText)

        val mismatchedPrefix = VibeBuffer(longDraft, tamperAfterFirst = "completely unrelated draft")
        assertEquals(PaneDraftAction.Outcome.PARTIAL, action().clear("srv", vibePane, longDraft, { true }, mismatchedPrefix))
        assertEquals(1, mismatchedPrefix.writes.size)

        val dialogCovered = VibeBuffer(longDraft, tamperAfterFirst = "Allow command execution?\n❯ 1. Yes\n  2. No\nEnter to select")
        assertEquals(PaneDraftAction.Outcome.UNCERTAIN, action().clear("srv", vibePane, longDraft, { true }, dialogCovered))
        assertEquals(1, dialogCovered.writes.size)
    }

    // ---- 2.3.6 (A): the log decides whether a draft went -------------------------------------

    /** Log items; each gets its own key, since a log can hold the same words twice. */
    private fun items(vararg rows: String): List<com.billmongan.herdrdroid.transcript.Item> =
        rows.mapIndexed { i, text -> com.billmongan.herdrdroid.transcript.UserItem("k$i", text) }

    /** One logged message that is still on its way. */
    private fun sending(text: String) = com.billmongan.herdrdroid.transcript.UserItem("s1", text, sending = true)

    @Test fun `the log counts the same words however the box wrapped them`() {
        val sent = "Please draft the reply about the vault push"
        // A long draft lands as one record whose rows break at other words.
        assertEquals(1, logSends(items("Please draft the reply\nabout the vault push"), sent))
        assertEquals(1, logSends(items(sent), sent))
        assertEquals(0, logSends(items("a different message"), sent))
    }

    /** The brief: the same text sent twice on purpose is two sends, not one "present". */
    @Test fun `the log counts the text sent twice as two`() {
        val sent = "run it again"
        assertEquals(2, logSends(items(sent, sent), sent))
        assertEquals(3, logSends(items(sent, sent, sent), sent))
    }

    @Test fun `a message still on its way and other items are not counted`() {
        val sent = "run it again"
        assertEquals(0, logSends(listOf(sending(sent)), sent))
        assertEquals(0, logSends(listOf(com.billmongan.herdrdroid.transcript.TextItem("a", "run it again")), sent))
        assertEquals(0, logSends(emptyList(), sent))
        assertEquals(0, logSends(items(sent), "   "))
    }
}
