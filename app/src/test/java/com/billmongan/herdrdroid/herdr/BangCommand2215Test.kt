package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.questions.BangCardStore
import com.billmongan.herdrdroid.transcript.NoteItem
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.15 (Bill, 2026-12-04: "when an agent asks to run a command with ! Herdrdroid catches it and asks for approval via
 * a question card and sends it into chat"): finding "!" requests in an agent's newest turn, what may be typed, and the
 * cards' dedupe.
 */
class BangCommand2215Test {
    private fun pane(id: String, agent: String, session: String = "s1") =
        Pane(id, "tab", "w1", agent, Status.IDLE, "", ".", sessionId = session, terminalId = "t-$id")

    private fun resource(name: String) = javaClass.classLoader!!.getResource("screens/bang-2.2.15/$name")!!.readText()

    @Test fun theConversationsOwnExampleIsOneRunnableCommand() {
        val found = BangCommands.find(resource("claude-run-it-yourself.md"))
        assertEquals(1, found.size)
        val r = found.single()
        assertEquals("python3 -I /path/to/credits.py anthropic=100 && ~/bin/tool --restart", r.command)
        assertEquals("! python3 -I /path/to/credits.py anthropic=100 && ~/bin/tool --restart", r.sendText)
        assertTrue(r.fenced)
        assertFalse(r.multiLine)
    }

    @Test fun aMixedTurnFindsEachRequestAndSkipsQuotesAndOperators() {
        val found = BangCommands.find(resource("claude-mixed-turn.md"))
        assertEquals(listOf(
            "ss -ltnp",
            "docker run --rm \\\n    -v \"\$PWD\":/work \\\n    example/image:latest make test",
            "git status\n! git log --oneline -3",
        ), found.map { it.command })
        // The quoted "rm -rf build" (inline and fenced) is someone else's words: never a card.
        assertTrue(found.none { "rm -rf" in it.command })
        assertEquals("! ss -ltnp", found[0].sendText)
        // Backslash-continued lines are one command, joined as the shell joins them.
        assertEquals("! docker run --rm     -v \"\$PWD\":/work     example/image:latest make test", found[1].sendText)
        // Two separate commands in one block: Copy only.
        assertNull(found[2].sendText)
        assertTrue(found[2].multiLine)
    }

    @Test fun inlineSpanAsInARunItYourselfSentence() {
        val r = BangCommands.find("Please run `! some-cmd --flag value` yourself, then tell me.").single()
        assertEquals("some-cmd --flag value", r.command)
        assertEquals("! some-cmd --flag value", r.sendText)
        assertFalse(r.fenced)
        // Double-backtick spans with padding work too.
        assertEquals("echo `date`", BangCommands.find("Run `` ! echo `date` `` now.").single().command)
    }

    @Test fun fencesWithInfoStringsTildesAndIndentation() {
        assertEquals("ls -la", BangCommands.find("```sh\n! ls -la\n```").single().command)
        assertEquals("ls -la", BangCommands.find("~~~\n\n! ls -la\n\n~~~").single().command)
        assertEquals("ls -la", BangCommands.find("  ```\n  ! ls -la\n  ```").single().command)
        // A fence left open by a cut-off reply still counts, to the end of the text.
        assertEquals("make test", BangCommands.find("Run:\n```\n! make test").single().command)
        // A longer fence closes only on a fence at least as long.
        assertEquals("a\n```\nb", BangCommands.find("````\n! a\n```\nb\n````").single().command)
    }

    @Test fun directRequestsKeepTheExactShellText() {
        for (ask in listOf("Run this:", "Please run", "You can run", "Ask Bill to run", "Run:")) {
            assertEquals("git status", BangCommands.find("$ask `git status`").single().command)
        }
        assertEquals("git status", BangCommands.find("Please run git status").single().command)
        val script = "printf 'abc' && pwd; echo $(pwd) | cat\nprintf `date`"
        assertEquals(script, BangCommands.find("Run:\n\n```sh\n$script\n```").single().command)
    }

    @Test fun mentionsExamplesAndToolOutputNeverProposeARun() {
        for (s in listOf("The command `git status` shows changes.", "> Please run `pwd`",
            "For example, you can run `pwd`.", "Please run `pwd` to print the folder.",
            "```sh\nplease run pwd\n```", "Run:\n```sh\npwd", "Please run the tests when convenient.",
            "Run:\n```python\nprint(1)\n```", "`Please run pwd`", "    Please run `pwd`")) {
            assertTrue(s, BangCommands.find(s).isEmpty())
        }
        assertTrue(BangCommands.inNewestTurn(listOf(TextItem("old", "Please run `date`"),
            UserItem("u", "Run this: `pwd`"), NoteItem("tool", "Please run `ls`"))).isEmpty())
    }

    @Test fun overLimitAndTerminalControlsAreCopyOnly() {
        for (text in listOf("echo " + "x".repeat(4000), "echo \u001b[2J", "echo \u202eabc")) {
            val request = BangCommands.find("Run: `$text`").single()
            assertEquals(text, request.command)
            assertFalse(com.billmongan.herdrdroid.questions.BangCard("s", pane("p1", "pi"), request, 1).runnable)
        }
    }

    @Test fun claudeComposerCapability() = assertEquals(true, BangCommands.runsInComposer("claude"))
    @Test fun codexComposerCapability() = assertEquals(true, BangCommands.runsInComposer("codex"))
    @Test fun opencodeComposerCapability() = assertEquals(true, BangCommands.runsInComposer("opencode"))
    @Test fun agyComposerCapability() = assertEquals(true, BangCommands.runsInComposer("agy"))
    @Test fun grokComposerCapability() = assertEquals(true, BangCommands.runsInComposer("grok"))
    @Test fun copilotComposerCapability() = assertEquals(false, BangCommands.runsInComposer("copilot"))
    @Test fun piComposerCapability() = assertEquals(false, BangCommands.runsInComposer("pi"))
    @Test fun ompComposerCapability() = assertEquals(false, BangCommands.runsInComposer("omp"))
    @Test fun freehandComposerCapability() = assertEquals(false, BangCommands.runsInComposer("freehand"))
    @Test fun kiroComposerCapability() = assertEquals(false, BangCommands.runsInComposer("kiro"))
    @Test fun junieComposerCapability() = assertEquals(false, BangCommands.runsInComposer("junie"))
    @Test fun vibeComposerCapability() = assertEquals(false, BangCommands.runsInComposer("vibe"))
    @Test fun museComposerCapability() = assertEquals(true, BangCommands.runsInComposer("muse"))
    @Test fun hermesComposerCapability() = assertEquals(false, BangCommands.runsInComposer("hermes"))
    @Test fun hermestelegramComposerCapability() = assertEquals(false, BangCommands.runsInComposer("hermes-telegram"))

    @Test fun notificationAndLockScreenHaveNoCommandOrReplyAction() {
        val prompt = Prompt("Run this: `pwd && date`", emptyList())
        assertEquals("A pane proposes a command", com.billmongan.herdrdroid.notify.alertBody(prompt))
        assertEquals("A pane proposes a command", com.billmongan.herdrdroid.notify.alertText(prompt))
        assertTrue(com.billmongan.herdrdroid.notify.alertPlan(prompt).buttons.isEmpty())
    }

    @Test fun notRequests() {
        for (text in listOf(
            "```\nls -la\n```",                       // no "!"
            "```\n!ls -la\n```",                      // no space after "!"
            "```\necho hi\n! not first line\n```",    // "!" not on the first line
            "Use `!important` sparingly.",
            "Compare with `a != b`.",
            "The `!` key, and `! ` alone.",
            "! ls -la outside any code",
            "> ```\n> ! rm -rf /tmp/x\n> ```",
            "> run `! rm -rf /tmp/x` yourself",
            "```\n! \n```",
            "Type `! <command>` in the box to run it.",
            "For example `! your-cmd-here`, or `! ...`.",
        )) assertTrue(text, BangCommands.find(text).isEmpty())
    }

    @Test fun whatIsNeverTyped() {
        // A tab would drive completion, a control character a key: Copy only.
        assertNull(BangCommands.sendTextFor("ls\t-la"))
        assertNull(BangCommands.sendTextFor("ls \u001b[A"))
        assertNull(BangCommands.sendTextFor("! nested"))
        assertNull(BangCommands.sendTextFor("x".repeat(BangCommands.MAX_SEND_CHARS + 1)))
        // An escaped backslash at the end of a line is not a continuation.
        assertNull(BangCommands.sendTextFor("echo a\\\\\necho b"))
        assertEquals("! a  b", BangCommands.sendTextFor("a \\\n b"))
        assertTrue(BangCommands.sendable("! ls"))
        for (bad in listOf("ls", "!ls", "! ", "! a\nb", "! a\tb", "!  ")) assertFalse(bad, BangCommands.sendable(bad))
    }

    @Test fun threeDotRangesAreCommandsNotPlaceholders() {
        assertEquals("git diff main...HEAD", BangCommands.find("Run `! git diff main...HEAD`.").single().command)
    }

    @Test fun anotherSessionInThePaneStartsAfresh() {
        val store = BangCardStore()
        val req = BangCommands.find("`! make`")
        store.seen("s", pane("p1", "claude"), req, now = 1)
        assertTrue(store.cards.single().sameOccupant(pane("p1", "claude")))
        assertFalse(store.cards.single().sameOccupant(pane("p1", "claude", session = "s2")))
        store.seen("s", pane("p1", "claude", session = "s2"), req, now = 5)
        assertEquals(5, store.cards.single().seenAt)
        // A status change while the chat is not open drops the pane's cards until it is read again.
        store.dropPane("s", "p1")
        assertTrue(store.cards.isEmpty())
    }

    @Test fun duplicatesInATurnShowOnce() {
        val found = BangCommands.find("Run `! make` now.\n\n```\n! make\n```\nand again `! make`.")
        assertEquals(listOf("make"), found.map { it.command })
    }

    @Test fun onlyTheAgentsNewestTurnIsRead() {
        val items = listOf(
            TextItem("a1", "Earlier I asked: `! old-cmd`"),
            UserItem("u1", "done, and please run `! my-own-cmd` too"),
            TextItem("a2", "Thanks. Now run `! new-cmd`."),
            NoteItem("n1", "`! a-note`"),
            TextItem("a3", "```\n! second-new\n```"),
        )
        assertEquals(listOf("new-cmd", "second-new"), BangCommands.inNewestTurn(items).map { it.command })
        // Your message is the newest: no turn of the agent's to read.
        assertTrue(BangCommands.inNewestTurn(items + UserItem("u2", "`! x`")).isEmpty())
        assertTrue(BangCommands.inNewestTurn(emptyList()).isEmpty())
    }

    @Test fun whichAgentsRunBangCommandsFromTheirComposer() {
        for (a in listOf("claude", "Claude", "codex", "opencode", "opencode-second", "grok", "agy", "muse", "muse-bin-1.4.24", "claude-code"))
            assertTrue(a, BangCommands.runsInComposer(a))
        for (a in listOf("vibe", "omp", "pi", "copilot", "kiro", "hermes", "gemini", null))
            assertFalse("$a", BangCommands.runsInComposer(a))
    }

    @Test fun cardsShowOncePerPaneAndCommand() {
        val store = BangCardStore()
        val req = BangCommands.find("`! make test`")
        store.seen("s", pane("p1", "claude"), req, now = 10)
        store.seen("s", pane("p2", "codex"), req, now = 11)
        assertEquals(2, store.cards.size)
        val c1 = store.cards.first { it.paneId == "p1" }
        assertEquals("Claude asks you to run a command", c1.title)
        assertTrue(c1.runnable)
        // A later read keeps the first-seen time.
        store.seen("s", pane("p1", "claude"), req, now = 99)
        assertEquals(10, store.cards.first { it.paneId == "p1" }.seenAt)
        // Dismissed (or run): never shown again for that pane, even when the same turn is read again.
        store.settle(c1)
        store.seen("s", pane("p1", "claude"), req, now = 100)
        assertTrue(store.cards.none { it.paneId == "p1" })
        // The other pane's card is its own.
        assertEquals(1, store.cards.count { it.paneId == "p2" })
        // The agent went back to work (or a question opened): the pane's cards go, notes with them.
        val c2 = store.cards.single()
        store.note(c2, "Not sent")
        store.seen("s", pane("p2", "codex"), emptyList(), now = 120)
        assertTrue(store.cards.isEmpty())
        assertTrue(store.notes.isEmpty())
        // And come back once it is idle again with the same request unanswered.
        store.seen("s", pane("p2", "codex"), req, now = 130)
        assertEquals(1, store.cards.size)
    }

    @Test fun aSecondTapWhileSendingDoesNothing() {
        val store = BangCardStore()
        store.seen("s", pane("p1", "claude"), BangCommands.find("`! make`"), now = 1)
        val c = store.cards.single()
        assertTrue(store.beginSend(c))
        assertFalse(store.beginSend(c))
        store.endSend(c)
        assertTrue(store.beginSend(c))
    }

    @Test fun copyOnlyCards() {
        val store = BangCardStore()
        store.seen("s", pane("v", "vibe"), BangCommands.find("`! make`"), now = 1)
        store.seen("s", pane("c", "claude"), BangCommands.find("```\n! a\n! b\n```"), now = 1)
        assertTrue(store.cards.none { it.runnable })
    }

    @Test fun aNewOccupantReplacesTheOldCardAndASecondReadOfItKeepsItsTime() {
        val store = BangCardStore()
        val req = BangCommands.find("`! make`")
        store.seen("s", pane("p1", "claude", session = "s1"), req, now = 10)
        store.seen("s", pane("p1", "claude", session = "s2"), req, now = 11)
        // One card for the pane: the new session's, with its own time.
        val card = store.cards.single()
        assertEquals("s2", card.pane.sessionId)
        assertEquals(11, card.seenAt)
        // The same new session read again keeps that time.
        store.seen("s", pane("p1", "claude", session = "s2"), req, now = 12)
        assertEquals(11, store.cards.single().seenAt)
        // The first session coming back is a new occupant again: its card starts afresh.
        store.seen("s", pane("p1", "claude", session = "s1"), req, now = 13)
        assertEquals("s1", store.cards.single().pane.sessionId)
        assertEquals(13, store.cards.single().seenAt)
    }
}
