package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 2.2.33: what an agent's words must turn into as a command card. Every message here is simulated. Each test names one
 * fault that the independent card test found; it lists all the messages that go wrong, so one run shows the whole class.
 */
class CardBreakCommands2233Test {
    private val fence = "```"
    private fun block(command: String, lang: String = "bash") = "$fence$lang\n$command\n$fence"
    private fun commands(text: String) =
        BangCommands.requests(listOf(UserItem("u0", "go on"), TextItem("a1", text))).map { it.command }

    /** Every message of [cases] gives exactly its commands. */
    private fun cards(vararg cases: Pair<String, List<String>>) =
        assertEquals("", cases.mapNotNull { (text, want) -> commands(text).takeIf { it != want }?.let { "[$text]\n   gave $it\n   want $want" } }.joinToString("\n"))
    private fun card(vararg cases: Pair<String, String>) = cards(*cases.map { it.first to listOf(it.second) }.toTypedArray())
    private fun none(vararg texts: String) = cards(*texts.map { it to emptyList<String>() }.toTypedArray())

    /** A folder named "." or a word that looks like prose ends or starts many real commands. */
    @Test fun aBareCommandThatEndsInADotHasACard() = card(
        "Please run this in your terminal:\n\n! docker build -t app ." to "docker build -t app .",
        "Please run this:\n\n! pip install -e ." to "pip install -e .",
        "Please run this:\n\n! git add ." to "git add .",
    )

    @Test fun aBlockThatEndsInADotHasACard() = card(
        "Run this in your terminal:\n\n${block("docker build -t app .")}" to "docker build -t app .",
        "Please run this yourself:\n\n${block("git add .")}" to "git add .",
    )

    @Test fun aBareCommandThatStartsLikeAWordHasACard() = card(
        "Please run this:\n\n! tests/run.sh --all" to "tests/run.sh --all",
        "Please run this:\n\n! test -f config.yml && make" to "test -f config.yml && make",
        "Please run this:\n\n! gcloud storage cp build to/ --recursive" to "gcloud storage cp build to/ --recursive",
    )

    /** Why the agent can't do it itself says nothing against the request. */
    @Test fun aReasonBeforeTheRequestKeepsTheCard() = card(
        "I don't have sudo rights here, so please run `! sudo systemctl restart demo`." to "sudo systemctl restart demo",
        "Without your login I can't push, so please run `! gh auth login`." to "gh auth login",
        "It never works from here, so please run `! gh auth login`." to "gh auth login",
        "Rather than wait, please run `! make cache`." to "make cache",
        "The build failed: please run `! make clean`." to "make clean",
    )

    @Test fun aReasonBeforeABlockKeepsTheCard() = card(
        "I don't have sudo rights here, so please run this:\n\n${block("sudo systemctl restart demo")}" to "sudo systemctl restart demo",
        "I don't have permission to do that. Please run this:\n\n${block("sudo make install")}" to "sudo make install",
    )

    @Test fun twoCommandsInOneSentenceHaveTwoCards() = cards(
        "Please run `make a` and then `make b`." to listOf("make a", "make b"),
        "Please run `make a` and `make b`." to listOf("make a", "make b"),
    )

    /** The words above the block ask, with a full stop, a heading or nothing at their end. */
    @Test fun aRequestWithoutAColonHasACard() = card(
        "Please run the command below.\n\n${block("sudo make install")}" to "sudo make install",
        "Please run this command in your terminal.\n\n${block("sudo make install")}" to "sudo make install",
        "### Run this on your machine\n\n${block("sudo make install")}" to "sudo make install",
    )

    @Test fun aShellSessionBlockHasACardWithoutItsPrompt() = card(
        "Please run this command:\n\n${block("$ sudo make install", "console")}" to "sudo make install",
        "Please run this command:\n\n${block("$ sudo make install", "bash")}" to "sudo make install",
        "Please run this command:\n\n${block("$ sudo make install", "shell-session")}" to "sudo make install",
        "Please run this command:\n\n${block("sudo make install", "shellscript")}" to "sudo make install",
    )

    @Test fun aCommentAboveTheCommandInABlockKeepsTheCardAndNoBang() = card(
        "Please run this:\n\n${block("# Restart it\n! sudo systemctl restart demo")}" to "# Restart it\nsudo systemctl restart demo",
    )

    @Test fun aBangWithoutASpaceHasACard() = card(
        "Please run `!gcloud auth login`." to "gcloud auth login",
        "Please run this:\n\n$fence\n!gcloud auth login\n$fence" to "gcloud auth login",
    )

    /** "! " begins a comment or a rule in these languages. */
    @Test fun anotherLanguagesBlockHasNoCard() = none(
        "Here is the program:\n\n${block("! This program adds two numbers\nprogram add\nend program", "fortran")}",
        "The rule in the ignore file:\n\n${block("! build/keep.txt", "gitignore")}",
        "The change:\n\n${block("! int a = 2;", "diff")}",
        "The notebook cell:\n\n${block("! pip install demo\nimport demo", "python")}",
    )

    @Test fun aMentionedCommandHasNoCard() = none(
        "The card for `! make install` now closes.",
        "I fixed the bug where `! make install` ran twice.",
        "Tests cover `! make a` and `! make b`.",
        "`! make install` is what the README tells people to use.",
    )

    /** The agent asks whether it may run it; the card would have you run it too. */
    @Test fun theAgentsOwnOfferHasNoCard() = none(
        "Do you want me to run `! make deploy`?",
        "Shall I run `! make deploy`, or will you?",
        "I'm about to run `! make deploy`.",
    )

    /** A command with a gap to fill in can't run as it stands: its card names the gap and offers no Run. */
    @Test fun aCommandWithAGapIsNotOfferedToRun() {
        val gaps = mapOf("Please run `! ssh <user>@<host>`." to "<user>", "Please run `! demo login --key YOUR_API_KEY`." to "YOUR_API_KEY",
            "Please run `! sometool answer CODE no 1`." to "CODE", "Please run `! sometool answer NNNNNN no 1`." to "NNNNNN",
            "Replace TICKET with your number, then please run `! sometool close TICKET`." to "TICKET")
        for ((text, gap) in gaps) assertEquals(text, listOf<String?>(gap),
            BangCommands.requests(listOf(UserItem("u0", "go on"), TextItem("a1", text))).map { it.blank })
    }

    /** Capitals that are part of the command are no gap. */
    @Test fun ordinaryCapitalsAreNoGap() = assertEquals(emptyList<String>(), listOf(
        "git reset --hard HEAD", "cat README", "echo \$CODE", "CODE=1 make", "make DESTDIR=/tmp/x", "psql -c \"SELECT 1\"",
        "sort <in >out", "cat <<EOF", "echo '<b>x</b>'").filter { BangCommands.blankIn(it, "Please run it.") != null })

    /** How to answer later is an example, and the block to run now is the request. */
    @Test fun anExampleLineHasNoCardAndTheBlockDoes() = cards(
        "Please run this now:\n\n${block("! bash tool/install.sh")}\n\nAfter that, you can:\n\n1. answer with `! sometool answer 123456 yes 1 3 no 4`" to
            listOf("bash tool/install.sh"),
        "1. Run the block.\n2. After that, you answer with `! sometool answer 123456 yes 1`." to emptyList(),
        "For example `! sometool answer 123456 yes 1`." to emptyList(),
        "Later, `! sometool answer 123456 yes 1` answers it, with your own code in place of 123456." to emptyList(),
        "Please run this:\n\n${block("! make build")}\n\nThe report is what `! make report` prints." to listOf("make build"),
        "After that, please run `! make check`." to listOf("make check"),
        "Please run `make test`." to listOf("make test"),
    )

    /** More ways a find-more rule could turn prose into a card. */
    @Test fun proseStaysProse() = none(
        "I will run `! make deploy` after the tests.",
        "`!important` overrides the other rule.",
        "Never, under any circumstances, run `! make wipe`.",
        "The output was:\n\n${block("$ make deploy\ndone", "console")}",
        "Please run `! make a and then ! make b`.".replace("Please run ", "Tests cover "),
    )

    @Test fun askedForAgainInOtherWordsHasACard() {
        val got = BangCommands.requests(listOf(UserItem("u0", "go"), TextItem("a1", "Please run `! make install`."),
            UserItem("u1", "! make install"), TextItem("a2", "I fixed the Makefile. Please run `! make install` now.")))
        assertEquals(listOf("make install"), got.map { it.command })
    }

    /** Taking back one thing does not take back another. */
    @Test fun wordsAboutSomethingElseKeepAnOpenCard() {
        val wrong = listOf("No need to run the tests, I ran them already.", "Never mind the warning in the log.", "Never mind, the tests pass.").filter { later ->
            BangCommands.requests(listOf(UserItem("u0", "go"), TextItem("a1", "Please run `! gh auth login`."),
                UserItem("u1", "[FROM:codex] report"), TextItem("a2", later)), open = { true }).map { it.command } != listOf("gh auth login")
        }
        assertEquals(emptyList<String>(), wrong)
    }

    /** A name of a variable, or a command that reads the secret, hides nothing that you could not see. */
    @Test fun aCommandThatOnlyNamesASecretCanRun() {
        val masked = listOf("PGPASSWORD=\$PGPASSWORD psql -h db", "export TOKEN=\$(gh auth token)",
            "curl -H \"Authorization: Bearer \$TOKEN\" https://example.com/api", "git commit -m \"Fix token: refresh it early\"",
            "docker login --username demo --password-stdin < pw.txt").filter { BangCommands.shown(it) != it }
        assertEquals(emptyList<String>(), masked)
    }

    /** What the command prints may begin with its own name (simulated screens). */
    @Test fun outputThatRepeatsTheCommandNameStillCountsAsSent() {
        val wrong = listOf("grok", "agy", "muse", "opencode").filterNot { agent ->
            // OpenCode has no prompt mark: its empty box is read by its shape.
            val box = if (agent == "opencode") javaClass.getResource("/screens/opencode/run-as-command-2219/idle.ansi")!!.readText() else "❯ \n"
            bangCommandShown("  ! make test\n  make: *** No rule to make target 'test'.  Stop.\n\n$box", "make test", agent)
        }
        assertEquals(emptyList<String>(), wrong)
    }
}
