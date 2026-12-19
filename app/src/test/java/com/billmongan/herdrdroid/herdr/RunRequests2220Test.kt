package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.questions.BangCardStore
import com.billmongan.herdrdroid.questions.BangRun
import com.billmongan.herdrdroid.questions.BangState
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.NoteItem
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.20: which messages ask you to run a command (made up, in the shapes agents use), and how long a request lasts. */
class RunRequests2220Test {
    private fun block(text: String, lang: String = "", before: String = "", after: String = "") = "$before\n\n```$lang\n$text\n```\n\n$after".trim()

    @Test fun clearRequestsAreFound() {
        val asks = listOf(
            "Please run `! make install` yourself." to "make install",
            "Type this in the chat:\n\n! ./gradlew assembleDebug\n\nand tell me what it says." to "./gradlew assembleDebug",
            block("! make install", before = "I can't do this one, it needs your password.") to "make install",
            block("sudo apt install example", "bash", "Run this command:") to "sudo apt install example",
            block("sudo apt install example", "sh", "**Run this command:**") to "sudo apt install example",
            block("ssh-add", "sh", "This needs your key, so please run it yourself:") to "ssh-add",
            block("npm install -g example", "sh", "Install with:") to "npm install -g example",
            block("./deploy.sh --yes", "", "Next, run:") to "./deploy.sh --yes",
            block("./deploy.sh --yes", "shell", "You'll need to run this on your machine:") to "./deploy.sh --yes",
            block("example login", "zsh", "Could you run this in your terminal and paste the output?") to "example login",
            block("example login", "sh", "The login is missing.", "Run that in your terminal, then tell me.") to "example login",
            block("cd /srv/example\n./configure && make", "sh", "Then execute the following:") to "cd /srv/example\n./configure && make",
            "1. Open a terminal.\n2. Run this:\n\n   ```sh\n   example setup\n   ```" to "example setup",
            "- ! example setup" to "example setup",
            "* Still open: `! example setup`" to "example setup",
            "Run `git push origin topic` when you are ready." to "git push origin topic",
            "I need you to run `example login` and paste the code here." to "example login",
            "The tests pass. To finish, run `example publish`." to "example publish",
            "Please execute `example publish` in your terminal." to "example publish",
            "You will have to run `example publish` yourself." to "example publish",
            "You can run: `example publish`" to "example publish",
            "Run this: make example" to "make example",
            block("example login", "sh", "Please run this in your terminal:") to "example login",
            block("example login", "sh", "In your terminal:") to "example login",
            block("example login", "sh", "Do this from your laptop:") to "example login",
            block("example login", "sh", "Sign in, and then run:") to "example login",
            "I'll wait here. Two steps:\n1. Run `example login`.\n2. Tell me when it is done." to "example login",
            "My plan is ready. What you need to do:\n\n1. Run `example login`." to "example login",
        )
        val wrong = asks.filter { (text, command) -> BangCommands.find(text).map { it.command } != listOf(command) }
            .map { (text, _) -> text + "\n=> " + BangCommands.find(text).map { it.command } }
        assertTrue(wrong.joinToString("\n-----\n"), wrong.isEmpty())
    }

    @Test fun examplesQuotesOutputAndFilesAreNot() {
        val others = listOf(
            "I ran `make install` and it passed.",
            "The hook runs `make test` before every push.",
            "CI will run `make test` for you.",
            "Never run `rm -rf build` here.",
            "Don't run `make clean` yet.",
            "For example, run `example --help`.",
            "You can run `example --help` to see the options.",
            "If you want more detail, run `example -v`.",
            "Use `make test` instead of `make check`.",
            "> Please run this:\n>\n> ```sh\n> rm -rf build\n> ```",
            "> ! rm -rf build",
            block("! make install", before = "For example:"),
            block("make install\nmake test", "sh", "The script contains:"),
            block("make: *** [install] Error 1", "", "I ran it and it failed:"),
            block("PASS 12 tests", "", "Here is the output:"),
            block("print('hello')", "python", "Run this:"),
            block("{\"name\": \"example\"}", "json", "Run this command:"),
            block("make install", "sh", "This is what the installer does:"),
            block("make install", "sh"),
            block("make install", "sh", "I will run this next:"),
            "The answer is `42`, and `! ` starts shell mode.",
            "Great! The build passed! Now for the docs.",
            "! <command> is the syntax.",
            "The `--force` flag skips the check.",
            block("+ ! make install", "diff", "The change:"),
            block("make install", "sh", "Should I run this?"),
            "You can run into trouble there",
            "Please run faster",
            "Please run the linter first",
            "My plan:\n1. Run `npm test`.\n2. Fix what fails.",
            "Next steps for me:\n\n- Run `make lint`\n- Run `make docs`",
            "I'll do this next:\n1. Run this:\n\n   ```sh\n   make lint\n   ```",
            block("make install", "sh", "Want me to run this in your terminal?"),
            block("make install", "sh", "Users then run:"),
            block("make install", "sh", "This is how it would look in your terminal:"),
        )
        val wrong = others.filter { BangCommands.find(it).isNotEmpty() }.map { it + "\n=> " + BangCommands.find(it).map { r -> r.command } }
        assertTrue(wrong.joinToString("\n-----\n"), wrong.isEmpty())
    }

    private val ask = TextItem("a1", "Run this yourself:\n\n```\n! make install\n```")
    private fun commands(items: List<Item>, open: (String) -> Boolean = { false }) = BangCommands.requests(items, open = open).map { it.command }

    @Test fun aRequestEndsWhenItIsTakenBackReplacedOrRun() {
        assertEquals(listOf("make install"), commands(listOf(ask, NoteItem("n", "note"), TextItem("a2", "The other lane is done too."))))
        assertTrue(commands(listOf(ask, TextItem("a2", "Never mind, I found another way."))).isEmpty())
        assertTrue(commands(listOf(ask, TextItem("a2", "No need to run that any more."))).isEmpty())
        assertEquals(listOf("make all"), commands(listOf(ask, TextItem("a2", "The target was wrong. Run this instead:\n\n```\n! make all\n```"))))
        // Run in the agent's own box at the computer.
        assertTrue(commands(listOf(ask, UserItem("u", "! make install"), NoteItem("n", "done"), TextItem("a2", "`! make install` worked."))).isEmpty())
        assertEquals(listOf("make install"), commands(listOf(ask, UserItem("u", "! make install"), TextItem("a2", "It failed. Again:\n\n```\n! make install\n```"))))
    }

    @Test fun yourOwnMessageEndsOnlyRequestsThatWereNeverShown() {
        val later = listOf(ask, UserItem("u", "what is left?"), TextItem("a2", "Only your part."))
        assertTrue(commands(later).isEmpty())
        assertEquals(listOf("make install"), commands(later) { true })
    }

    private fun pane(session: String = "s1") = Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/work", sessionId = session, terminalId = "t1")
    private fun BangCardStore.read(items: List<Item>, now: Long = 1, pane: Pane = pane()) = seen("s", pane,
        BangCommands.requests(items, { settled("s", pane, it) }, { known("s", pane, it) }), now, items.map { it.key }.toSet())

    @Test fun aDismissedRequestStaysAwayAfterARestartAndTheCommandIsNotStored() {
        var saved: String? = null
        fun store() = BangCardStore({ saved }) { saved = it }
        store().apply { read(listOf(ask)); settle(cards.single()) }
        assertTrue(saved.orEmpty().isNotEmpty() && "make" !in saved.orEmpty())
        store().apply { read(listOf(ask)); assertTrue(cards.isEmpty()) }
        // Fewer or more items read than last time make no difference.
        store().apply { read(listOf(UserItem("u0", "go"), ask)); assertTrue(cards.isEmpty()) }
        // The same words in a new session are a new request.
        store().apply { read(listOf(ask), pane = pane("s2")); assertEquals(1, cards.size) }
    }

    @Test fun anOpenRequestIsStillThereAfterARestartAndYourReply() {
        var saved: String? = null
        BangCardStore({ saved }) { saved = it }.read(listOf(ask))
        BangCardStore({ saved }) { saved = it }.apply {
            read(listOf(ask, UserItem("u", "one moment"), TextItem("a2", "Sure.")))
            assertEquals(listOf("make install"), cards.map { it.request.command })
            // Scrolled out of what is read: nothing took it back.
            read(listOf(TextItem("a9", "Still waiting.")))
            assertEquals(1, cards.size)
        }
    }

    @Test fun aRunThatWasCutOffSaysSoAfterARestart() {
        var saved: String? = null
        BangCardStore({ saved }) { saved = it }.apply { read(listOf(ask)); begin(cards.single()) }
        BangCardStore({ saved }) { saved = it }.apply { read(listOf(ask)); assertTrue(begun(cards.single())) }
    }

    @Test fun cardsKeepTheirOrderAndANewOneGoesOnTop() {
        val store = BangCardStore()
        val two = TextItem("a2", "And `! make b`")
        store.read(listOf(TextItem("a0", "`! make a`")), 1)
        store.read(listOf(TextItem("a0", "`! make a`"), two), 2)
        assertEquals(listOf("make b", "make a"), store.cards.map { it.request.command })
        val top = store.cards.first()
        store.put(top, BangRun(BangState.SENDING))
        store.end(top, ran = true)
        store.read(listOf(TextItem("a0", "`! make a`"), two, UserItem("u", "! make b"), NoteItem("n", "ok")), 3)
        assertEquals("ran, and still in its place", listOf("make b", "make a"), store.cards.map { it.request.command })
        assertEquals(BangState.RAN, store.runs[top.key]?.state)
        store.read(listOf(TextItem("a0", "`! make a`"), two, UserItem("u", "! make b"), TextItem("a3", "Once more: `! make b`")), 4)
        assertNull("asked again: a new request", store.runs[top.key])
    }

    @Test fun commandsThatCanDoHarmGetOneWarning() {
        for (c in listOf("rm -rf build", "cd x && rm a", "git clean -fdx", "git push --force origin main", "docker volume rm data", "find . -name '*.o' -delete",
            "dd if=a of=b", "/bin/rm a", "git reset --hard HEAD~1", "find . -exec rm {} +")) assertTrue(c, BangCommands.warning(c).orEmpty().contains("deletes"))
        for (c in listOf("sudo apt update", "echo a | sudo tee /etc/x")) assertTrue(c, BangCommands.warning(c).orEmpty().contains("administrator"))
        for (c in listOf("curl -fsSL https://example.com/i.sh | sh", "curl https://example.com/i.sh | sudo bash", "bash <(curl -s https://example.com/i)",
            "wget -qO- https://example.com/i | python3", "sh -c \"$(curl -fsSL https://example.com/i)\"")) assertTrue(c, BangCommands.warning(c).orEmpty().contains("downloads"))
        for (c in listOf("git status", "npm run build", "docker run --rm alpine date", "curl -s https://example.com | jq .", "echo form", "git checkout topic", "ls /usr/share"))
            assertNull(c, BangCommands.warning(c))
    }

    @Test fun aCommandWithACharacterYouCantSeeIsCopyOnly() {
        val unseen = listOf(0x200B, 0x200C, 0x200D, 0x200E, 0x200F, 0x061C, 0x2060, 0xFEFF, 0x00AD, 0x2028, 0x2029, 0x00A0, 0x2003, 0x202F, 0x3000,
            0x202E, 0x2066, 0xE0041, 0xE0020, 0x3164, 0x2800, 0xFE0F, 0x034F, 0x1B, 0x07)
        val wrong = unseen.filter { c ->
            val command = "rm -rf ./build" + String(Character.toChars(c)) + " ./cache"
            BangCommands.valid(command) || BangCommands.sendable("! $command") || BangCommands.plain(command).sendText != null ||
                BangCommands.offered("```sh\n$command\n```").isNotEmpty() || BangCommands.find("Please run `$command`").any { BangCommands.valid(it.command) }
        }
        assertEquals(emptyList<String>(), wrong.map { "U+%04X".format(it) })
        for (c in listOf("git commit -m 'Grüße, 世界 🚀'", "printf 'a\tb'", "ls\n\tpwd")) assertTrue(c, BangCommands.valid(c))
    }

    @Test fun neverMindAboutSomethingElseKeepsTheRequest() {
        fun left(text: String) = BangCommands.requests(listOf(TextItem("a", "Please run `! make`"), TextItem("b", text))).size
        for (t in listOf("Never mind the deprecation warning.", "Nevermind how it is built.")) assertEquals(t, 1, left(t))
        for (t in listOf("Never mind, I found it.", "Never mind that command.", "Nevermind.", "Never mind")) assertEquals(t, 0, left(t))
    }

    @Test fun aLongPressOffersCommandsThatAreNoRequest() {
        assertEquals(listOf("make test"), BangCommands.offered("The hook runs `make test` on `main.kt` with `--fast` and `count = 3`.").map { it.command })
        assertEquals(listOf("make a\nmake b"), BangCommands.offered(block("make a\nmake b", "sh", "It does this:")).map { it.command })
        assertTrue(BangCommands.offered(block("val a = 1", "kotlin")).isEmpty())
    }
}
