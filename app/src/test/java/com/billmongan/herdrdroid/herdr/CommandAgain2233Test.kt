package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.33: a long command as a paragraph of its own in single backticks, asked for in one reply and again in a later one. */
class CommandAgain2233Test {
    private val command = "cd ~/.config/demo && cp -p config.json config.json.before-threads && " +
        "jq '.server.threads=64' config.json.before-threads > config.json && ~/bin/demo-redeploy --restart"
    private val first = "**What it is:** the demo proxy handles **only 4 requests at once**. This raises the limit to 64 without showing " +
        "any keys, keeps a backup, and restarts the proxy, which briefly interrupts the panes:\n\n`! $command`\n\n" +
        "**The other idea: yes, I can do it.** I'd set it up like this:\n- **One provider:** a new, small settings file.\n\n" +
        "Secrets, `.env` files and private data stay off limits."
    private val second = "OK, I've dropped that idea. Nothing was set up there.\n\nYes, we can raise it.\n\n" +
        "The number is in the settings file that holds your keys, which I'm not allowed to open, so please run this one line:\n\n" +
        "`! $command`\n\nIt shows no keys and keeps a backup next to the file. It should finish with \"restarted (health 200)\".\n\n" +
        "After that, I'll restart the sweep and add more while the panes stay fast."

    private val settled = HashSet<String>()
    private fun requests(vararg items: Item) = BangCommands.requests(items.toList(), { it in settled })
    private val ask1 = arrayOf(UserItem("u1", "What is it?"), TextItem("a1", first))
    private val ask2 = arrayOf(UserItem("u2", "Can we raise the limit?"), TextItem("a2", second))

    @Test fun eachReplyAsksForTheWholeCommand() {
        for (text in listOf(first, second)) {
            val r = BangCommands.find(text).single()
            assertEquals(command, r.command)
            assertEquals("! $command", r.sendText)
        }
        assertEquals(command, requests(*ask1, *ask2).single().command)
    }

    @Test fun aCommandDismissedOnceIsAskedForAgainByALaterReply() {
        settled += requests(*ask1).single().ids
        assertEquals("dismissed", emptyList<BangRequest>(), requests(*ask1))
        val again = requests(*ask1, *ask2).single()
        assertEquals(command, again.command)
        assertEquals("a2", again.item)
        settled += again.ids
        assertEquals("and dismissed again", emptyList<BangRequest>(), requests(*ask1, *ask2))
    }

    @Test fun aCommandThatRanIsAskedForAgainByALaterReply() {
        val ran = UserItem("r", "! $command")
        settled += requests(*ask1).single().ids
        assertEquals(emptyList<BangRequest>(), requests(*ask1, ran))
        assertEquals("a2", requests(*ask1, ran, *ask2).single().item)
        assertEquals("ran after the last request", emptyList<BangRequest>(), requests(*ask1, ran, *ask2, UserItem("r2", "! $command")))
        // The same on a bare line.
        settled += requests(TextItem("a", "Run `! make x`.")).single().ids
        assertEquals("make x", requests(TextItem("a", "Run `! make x`."), UserItem("r3", "! make x"), UserItem("u", "ok"),
            TextItem("a3", "Please run this for the new file:\n\n! make x\n\nThen tell me.")).single().command)
    }

    /** What names an answered command without asking for it still opens nothing. */
    @Test fun aMentionOfAnAnsweredCommandOpensNoCard() {
        val ask = TextItem("a", "Run `! make x`.")
        val before = arrayOf(ask, UserItem("r", "! make x"), UserItem("u", "ok"))
        // The app remembers a request that ran.
        settled += requests(ask).single().ids
        for (text in listOf("`! make x` worked.", "Good: `! make x` did it, so nothing is left.", "You ran:\n\n`! make x`", "That ran:\n\n! make x", "Done so far:\n\n- `! make x`",
            "Type `! <command>` in the box.", "To undo it, run this:\n\n`! make x`"))
            assertEquals(text, emptyList<BangRequest>(), requests(*before, TextItem("b", text)))
    }

    /** The command wrapped as Claude Code draws it, at three widths: a run is seen, and one that it holds too, so the card closes. */
    @Test fun theWrappedCommandIsKnownOnTheScreenAtEveryWidth() {
        for (width in listOf(40, 60, 120)) {
            val rows = ArrayList<String>()
            for (word in "! $command".split(' ')) {
                if (rows.isEmpty() || rows.last().length + 1 + word.length > width) rows += if (rows.isEmpty()) word else "  $word"
                else rows[rows.lastIndex] = rows.last() + " " + word
            }
            val edge = "─".repeat(width)
            fun screen(result: String) = rows.joinToString("\n") + "\n  ⎿  $result\n\n$edge\n❯ \n$edge\n  ⏵⏵ bypass permissions on"
            assertTrue("$width ran", bangCommandShown(screen("restarted (health 200)"), command, "claude"))
            assertFalse("$width another", bangCommandShown(screen("ok"), command.replace("64", "8"), "claude"))
            assertTrue("$width held", sameBang(claudeWaitingBangs(screen("Queued · ctrl+enter to send now")).single(), "! $command"))
        }
    }
}
