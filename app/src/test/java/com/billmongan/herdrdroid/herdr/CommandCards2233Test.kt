package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.33: which commands of a message open a card when others are only offered, and how Claude Code shows a command it holds. */
class CommandCards2233Test {
    private val undo = "To undo it, run this before the permissions install:"
    private val ready = "The change is tested and ready for you to install:"
    private fun requests(text: String) = BangCommands.requests(listOf(TextItem("a", text))).map { it.command }
    private fun offered(text: String) = BangCommands.offered(text).map { it.command }.toSet()

    @Test fun onlyTheRequestedOneOfTwoCommandsOpensACardInEitherOrder() {
        val both = setOf("bash rules/undo.sh", "bash rules/install.sh")
        for (gap in listOf("\n", "\n\n")) {
            val a = "$undo$gap`! bash rules/undo.sh`"
            val b = "$ready$gap`! bash rules/install.sh`"
            for (text in listOf("$a\n\n$b", "$b\n\n$a")) {
                assertEquals(text, listOf("bash rules/install.sh"), requests(text))
                assertEquals("the long press keeps both", both, offered(text))
            }
        }
        val fenced = "$undo\n\n```\n! bash rules/undo.sh\n```\n\n$ready\n\n```\n! bash rules/install.sh\n```"
        assertEquals(listOf("bash rules/install.sh"), requests(fenced))
        assertEquals(both, offered(fenced))
        val bare = "$ready\n\n! bash rules/install.sh\n\n$undo\n\n! bash rules/undo.sh"
        assertEquals(listOf("bash rules/install.sh"), requests(bare))
        assertEquals(both, offered(bare))
    }

    @Test fun aCommandOfferedAsOptionalOpensNoCardButStaysInTheMenu() {
        val wrong = listOf(
            "To undo it, run `! make x`.",
            "To revert: `! make x`",
            "If something breaks, to roll it back later run `! make x`.",
            "Undo: `! make x`",
            "- Rollback: `! make x`",
            "## Undo\n\n`! make x`",
            "Optional: `! make x`",
            "If you want more detail, run `! make x`.",
            "Only if the install fails: `! make x`",
            "For example: `! make x`",
            "For instance:\n\n! make x",
            "An example:\n\n`! make x`",
            "If you need to undo it:\n\n`! make x`",
            "To undo it, run `make x`.",
            "To undo it, run this command:\n\n```sh\nmake x\n```",
        ).filter { requests(it).isNotEmpty() || offered(it) != setOf("make x") }
        assertTrue(wrong.joinToString("\n-----\n") { "$it\n=> ${requests(it)} ${offered(it)}" }, wrong.isEmpty())
    }

    @Test fun aRealRequestNearOptionalWordsKeepsItsCard() {
        val wrong = listOf(
            "Please run `! git revert HEAD`.",
            "Ready for you to install:\n\n`! bash undo-example.sh --revert`",
            "$ready\n\n```\n! make undo\n```",
            "You can undo this at any time. Run `! make x`",
            "For example, the old path failed. Now run `! make x`",
            "If you want to undo it later, tell me.\n\n`! make x`",
            "I need you to undo the last step:\n\n`! make x`",
            "To roll back the broken release, please run `! make x`.",
            "If you want me to go on, run `! make x`.",
            "This reverted the change; run `! make x`.",
            "To undo it, run `! make old`. When you are ready, run `! make x`.",
        ).filter { text -> requests(text).singleOrNull()?.let { it in setOf("make x", "make undo", "git revert HEAD", "bash undo-example.sh --revert") } != true }
        assertTrue(wrong.joinToString("\n-----\n") { "$it\n=> ${requests(it)}" }, wrong.isEmpty())
    }

    @Test fun commandsUnderOneOptionalLeadInAreAllOptional() {
        assertEquals(emptyList<String>(), requests("To undo it: `! make a` and then `! make b`"))
        assertEquals(emptyList<String>(), requests("To undo it:\n- `! make a`\n- `! make b`"))
        // Not surely under it any more: the card stays.
        assertEquals(listOf("make b"), requests("To undo it:\n\n`! make a`\n\n`! make b`"))
    }

    // The screens of Claude Code 2.1.355, with made-up commands.
    private val edge = "─".repeat(46)
    private fun screen(chat: String, box: String = "Press up to edit queued messages", footer: String = "  ⏵⏵ bypass permissions on (shift+tab to cycle) · esc to interrupt") =
        "$chat\n\n$edge\n❯ $box\n$edge\n$footer"
    private val running = "! sleep 25\n  ⎿  Running… (5s)\n     (ctrl+b twice to run in background)"

    @Test fun theCommandsClaudeHoldsAreReadOffItsQueue() {
        fun held(chat: String) = claudeWaitingBangs(screen(chat))
        assertEquals(emptyList<String>(), held(running))
        assertEquals(listOf("! make a"), held("$running\n\n! make a\n  ⎿  Queued · ctrl+enter to send now"))
        assertEquals(listOf("! make a", "! make b"), held("$running\n\n! make a\n\n! make b\n  ⎿  Queued · ctrl+x ctrl+s to send now"))
        // The first of the two has started.
        assertEquals(listOf("! make b"), held("! make a\n  ⎿  ok\n\n  Running 1 shell command…\n\n! make b\n  ⎿  Queued · ctrl+enter to send now\n\n✻ Working… (4s)"))
        val long = held("! bash step.sh --first \n  alpha/beta/gamma/delta/epsilon/zeta \n  --second x && echo done\n  ⎿  Queued · ctrl+enter to send now").single()
        assertTrue(sameBang(long, "! bash step.sh --first alpha/beta/gamma/delta/epsilon/zeta --second x && echo done"))
        assertFalse(sameBang(long, "! bash step.sh --first alpha"))
        // A message in the queue is no command.
        assertEquals(listOf("! make a"), held("❯ now the docs\n\n! make a\n  ⎿  Queued · ctrl+enter to send now"))
        assertEquals(emptyList<String>(), held("❯ now the docs\n  ⎿  Queued · ctrl+enter to send now"))
    }

    /** The first word of the command also stands in the footer ("permissions", "shift") or in the reply: it was still sent. */
    @Test fun aCommandIsFoundOnTheScreenThoughItsFirstWordStandsBelowItToo() {
        assertTrue(bangCommandShown(screen("$running\n\n! sh setup.sh\n  ⎿  Queued · ctrl+enter to send now"), "sh setup.sh", "claude"))
        assertTrue(bangCommandShown(screen("! rm build.log\n  ⎿  (Bash completed with no output)", ""), "rm build.log", "claude"))
        assertTrue(bangCommandShown(screen("! make a\n  ⎿  ok\n\n● The make target passed.", ""), "make a", "claude"))
        assertFalse(bangCommandShown(screen("! sh other.sh\n  ⎿  ok", ""), "sh setup.sh", "claude"))
        assertFalse("an older one", bangCommandShown(screen("! sh setup.sh\n  ⎿  ok\n\n! make a\n  ⎿  ok", ""), "sh setup.sh", "claude"))
    }

    @Test fun aRunCountsOnlyAfterTheRequest() {
        val ask = TextItem("a", "Please run `! make x`.")
        val request = BangCommands.requests(listOf(ask)).single()
        val run = UserItem("u", "! make x")
        fun ran(vararg items: Item) = BangCommands.ranSince(items.toList(), request)
        assertTrue(ran(ask, run))
        assertTrue("the request scrolled out", ran(run))
        assertFalse(ran(run, ask))
        assertFalse(ran(ask))
        assertFalse(ran(ask, UserItem("u", "! make other")))
        assertFalse("still on its way from the phone", ran(ask, run.copy(sending = true)))
    }
}
