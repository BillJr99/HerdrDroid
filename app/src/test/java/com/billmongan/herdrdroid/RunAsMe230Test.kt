package com.billmongan.herdrdroid

import android.os.Looper
import com.billmongan.herdrdroid.BangSend2215VmTest.Fixture
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.questions.AsMe
import com.billmongan.herdrdroid.questions.BangCard
import com.billmongan.herdrdroid.questions.BangCardStore
import com.billmongan.herdrdroid.questions.CODE_NOT_TAKEN
import com.billmongan.herdrdroid.questions.MAY_HAVE_RUN
import com.billmongan.herdrdroid.questions.SHELL_UNCLEAR
import com.billmongan.herdrdroid.questions.SHELL_WAITS
import com.billmongan.herdrdroid.questions.ShellAsk
import com.billmongan.herdrdroid.questions.asMe
import com.billmongan.herdrdroid.questions.askShellRun
import com.billmongan.herdrdroid.questions.bangRun
import com.billmongan.herdrdroid.questions.confirmShellRun
import com.billmongan.herdrdroid.questions.dismissBangCard
import com.billmongan.herdrdroid.questions.marked
import com.billmongan.herdrdroid.questions.oddNames
import com.billmongan.herdrdroid.questions.runBangCommand
import com.billmongan.herdrdroid.ssh.ExecResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File

/**
 * 2.3.0 (the user: "require my totp to do it so it proves it is me"): Run as me, from the form to a real shell. The app's own
 * command line and its program run for real here, in a folder and against a code tool that are made up for each test.
 */
@RunWith(RobolectricTestRunner::class)
class RunAsMe230Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    /** A made-up computer: [code] is right once. The link breaks at the first reply that has [breaksAt]. */
    private class Computer(val f: Fixture) {
        val dir: File = java.nio.file.Files.createTempDirectory("run-as-me").toRealPath().toFile()
        val code = "482915"
        var breaksAt: String? = null
        /** Every program's command line, and what went over standard input. */
        val sent = mutableListOf<String>()
        val typed = mutableListOf<String>()
        var process: Process? = null

        fun tool(body: String) = File(dir, "codes").apply { writeText("#!/bin/sh\n$body\n"); setExecutable(true) }

        init {
            tool("""echo "${'$'}*" >> "$dir/calls"; IFS= read -r c; [ "${'$'}c" = $code ] && [ ! -e "$dir/used" ] || exit 7; : > "$dir/used"; echo '{"v":1,"ok":true}'""")
            f.setPane(f.pane.copy(cwd = dir.path))
            f.intercept = { c -> if (" find-tool " in c) ExecResult(0, "$dir/codes", "") else null }
            f.vm.changeRunAsMe("bang", true)
            f.asMeForReal = { command, lines, onText -> withContext(Dispatchers.IO) {
                sent += command
                val p = ProcessBuilder("sh", "-c", command).directory(dir).redirectErrorStream(true).apply { environment()["HOME"] = dir.path }.start()
                process = p
                try {
                    coroutineScope {
                        val keys = launch { for (l in lines) { typed += l; runCatching { p.outputStream.write((l + "\n").toByteArray()); p.outputStream.flush() } } }
                        for (line in p.inputStream.bufferedReader().lineSequence()) {
                            onText(line + "\n")
                            if (breaksAt?.let { it in line } == true) throw java.io.IOException("broken pipe")
                        }
                        keys.cancel()
                    }
                    p.waitFor()
                } finally { runCatching { p.outputStream.close() } }
            } }
        }
        fun file(name: String) = File(dir, name)
        val calls get() = file("calls").takeIf { it.exists() }?.readLines().orEmpty().size
    }

    private fun computer(agent: String = "claude", block: Fixture.(Computer) -> Unit) {
        val f = Fixture(agent, "")
        val c = Computer(f)
        try { f.block(c) } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
            c.process?.destroyForcibly()
            c.dir.deleteRecursively()
        }
    }

    private fun until(what: String, holds: () -> Boolean) {
        val end = System.nanoTime() + 30_000_000_000L
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (holds()) return
            check(System.nanoTime() < end) { "never: $what" }
            Thread.sleep(10)
        }
    }
    private fun still() = repeat(30) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }

    private fun Fixture.shell(card: BangCard) = vm.bangCards.shells[card.key]
    private fun Fixture.form(card: BangCard): ShellAsk {
        vm.askShellRun(card)
        until("the form") { shell(card)?.running != true }
        return checkNotNull(vm.bangCards.shellAsk) { "no form: ${shell(card)?.line}" }
    }
    private fun Fixture.run(card: BangCard, code: String) {
        vm.confirmShellRun(form(card), code)
        until("an end") { shell(card)?.running != true }
    }
    private fun block(vararg lines: String) = "Please run this yourself:\n\n```\n" + lines.joinToString("\n") + "\n```"

    // ---- Who may ask ----

    @Test fun itIsOffUntilTheUserTurnsItOnForTheServer() = computer { c ->
        vm.changeRunAsMe("bang", false)
        val card = card("Please run `! touch ran`")
        assertEquals(AsMe.OFF, vm.asMe("bang"))
        vm.askShellRun(card); still()
        assertNull(vm.bangCards.shellAsk)
        vm.changeRunAsMe("bang", true)
        val ask = form(card)
        vm.changeRunAsMe("bang", false)
        vm.confirmShellRun(ask, c.code); still()
        assertFalse(c.file("ran").exists())
        assertTrue(c.sent.isEmpty())
    }

    /** No message, batch, link or notice opens or sends the form: only the card's own button and the form itself call these. */
    @Test fun nothingButTheCardAndItsFormReachesIt() {
        val main = File("src/main/java").takeIf { it.isDirectory } ?: File("app/src/main/java")
        for ((call, places) in mapOf(
            "askShellRun(" to setOf("ShellRun.kt", "BangCommandCard.kt"), "confirmShellRun(" to setOf("ShellRun.kt", "BangCommandCard.kt"),
            "runAsMe(" to setOf("OwnShell.kt", "ShellRun.kt"), "shellAsk = " to setOf("ShellRun.kt", "BangCards.kt", "BangCommandCard.kt"),
        )) assertEquals(call, places, main.walk().filter { it.extension == "kt" && Regex("(?<![A-Za-z])" + Regex.escape(call)).containsMatchIn(it.readText()) }.map { it.name }.toSet())
        assertFalse("a card's store opens no form", "shellAsk = Shell" in main.walk().single { it.name == "BangCards.kt" }.readText())
    }

    @Test fun withoutACodeToolThereIsNoForm() = computer { c ->
        val card = card("Please run `! touch ran`")
        for ((want, set) in listOf<Pair<AsMe, Fixture.() -> Unit>>(AsMe.NEEDS_CODE to { codeTool.active = null }, AsMe.OLD_TOOL to { codeTool.old = true },
            AsMe.NEEDS_TOOL to { intercept = { x -> if (" find-tool " in x) ExecResult(127, "", "") else null } })) {
            set()
            vm.askShellRun(card)
            until("an answer") { shell(card)?.running == false }
            assertNull(vm.bangCards.shellAsk)
            assertTrue(shell(card)!!.line, "needs the server's code tool" in shell(card)!!.line)
            assertEquals(want, vm.asMe("bang"))
        }
        assertTrue(c.sent.isEmpty())
    }

    /** 2.3.5: a code tool of the user's own that takes the code as its argument and answers in one word. */
    @Test fun aPlainToolChecksTheCodeOnceAndTheCommandRuns() = computer { c ->
        codeTool.plain = "key: present\nlocked out: no\n"
        c.tool("""echo "${'$'}*" >> "${c.dir}/calls"; [ "${'$'}*" = "check ${c.code}" ] && { echo PASS; exit 0; }; echo FAIL; exit 1""")
        val card = card("Please run `! echo x >> ran`")
        run(card, "000000")
        val again = checkNotNull(vm.bangCards.shellAsk)
        assertEquals(CODE_NOT_TAKEN, again.note); assertTrue(again.plain)
        assertEquals("one try for one code", listOf("check 000000"), c.file("calls").readLines())
        assertFalse(c.file("ran").exists())
        vm.confirmShellRun(again, c.code)
        until("an end") { shell(card)?.running == false }
        assertEquals("Ran as you, exit code 0.", shell(card)!!.line)
        assertEquals(listOf("check 000000", "check ${c.code}"), c.file("calls").readLines())
        assertEquals(AsMe.READY, vm.asMe("bang"))
        assertFalse("the app's own command line has no code", c.code in c.sent.toString())
    }

    @Test fun aLockedOrEmptyPlainToolIsSaidAndGetsNoCode() = computer { c ->
        val card = card("Please run `! touch ran`")
        for ((said, words, want) in listOf(Triple("key: present\nlocked out: yes\n", "Wait ten minutes", AsMe.READY), Triple("key: missing\nlocked out: no\n", "Not set up", AsMe.NEEDS_CODE))) {
            codeTool.plain = said
            vm.askShellRun(card)
            until("an answer") { shell(card)?.running == false }
            assertNull(vm.bangCards.shellAsk)
            assertTrue(shell(card)!!.line, words in shell(card)!!.line)
            assertEquals(want, vm.asMe("bang"))
        }
        assertTrue(c.sent.isEmpty())
    }

    // ---- The code ----

    @Test fun aRightCodeRunsItOnceAndIsNowhereAfterwards() = computer { c ->
        DiagLog.clear()
        val card = card("Please run `! echo hello; echo x >> ran`")
        val ask = form(card)
        assertEquals("Bang" to "u", ask.server to ask.login)
        assertEquals("${c.dir}/codes", ask.tool)
        vm.confirmShellRun(ask, c.code)
        vm.confirmShellRun(ask, c.code)
        until("an end") { shell(card)?.running == false }
        vm.confirmShellRun(ask, c.code); still()
        assertEquals("Ran as you, exit code 0.", shell(card)!!.line)
        assertEquals("hello", shell(card)!!.output)
        assertEquals("two taps, one run", listOf("x"), c.file("ran").readLines())
        assertEquals(1, c.sent.size); assertEquals(1, c.calls)
        assertEquals("the program, then the one request", 2, c.typed.size)
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val stored = File(app.applicationInfo.dataDir).walk().filter { it.isFile }.joinToString { it.readText(Charsets.ISO_8859_1) }
        val prefs = app.getSharedPreferences("run-cards", 0).all
        val everywhere = c.sent.toString() + commands + inputs + DiagLog.text() + vm.notice + vm.queued + vm.bangCards.shells + vm.bangCards.cards + ask + vm.bangCards.runs + stored + prefs
        assertFalse("the code is in no command, log or state", c.code in everywhere)
        assertFalse("nor is the command's text in the log", "echo hello" in DiagLog.text())
    }

    @Test fun aWrongOrUsedCodeRunsNothingAndTheFormAsksAgain() = computer { c ->
        val card = card("Please run `! echo x >> ran`")
        run(card, "000000")
        val again = checkNotNull(vm.bangCards.shellAsk)
        assertEquals(CODE_NOT_TAKEN, again.note)
        assertFalse(c.file("ran").exists())
        assertNull("nothing ran, and the card knows it", vm.bangRun(card).note)
        vm.confirmShellRun(again, c.code)
        until("an end") { shell(card)?.running == false }
        assertEquals(1, c.file("ran").readLines().size)
        vm.dismissBangCard(card)
        // The same code again, for another command.
        vm.bangCards.seen("bang", pane, com.billmongan.herdrdroid.herdr.BangCommands.find("Please run `! echo y >> ran`"), 1)
        run(vm.bangCards.cards.single(), c.code)
        assertEquals(CODE_NOT_TAKEN, vm.bangCards.shellAsk?.note)
        assertEquals(1, c.file("ran").readLines().size)
    }

    @Test fun anIncompleteCodeIsNotEvenSent() = computer { c ->
        val card = card("Please run `! touch ran`")
        val ask = form(card)
        for (code in listOf("", "48291", "4829151", "48291a", "482 915", "٤٨٢٩١٥")) vm.confirmShellRun(ask, code)
        still()
        assertTrue(c.sent.isEmpty())
        assertTrue("the form is still there", vm.bangCards.shellAsk === ask)
    }

    @Test fun aToolThatSaysNoForAnotherReasonIsSaidPlainly() = computer { c ->
        val card = card("Please run `! touch ran`")
        for ((body, words) in listOf("exit 9" to "too many wrong codes", "exit 3" to "no code is set up", "exit 5" to "does not take this login",
            "echo PASS" to "Update it", "exit 2" to "Update it", "exit 0" to "Update it")) {
            c.tool(body)
            run(card, c.code)
            assertNull(body, vm.bangCards.shellAsk)
            assertTrue("$body: ${shell(card)!!.line}", words in shell(card)!!.line)
        }
        c.file("codes").delete()
        run(card, c.code)
        assertTrue(shell(card)!!.line, "did not answer" in shell(card)!!.line)
        assertFalse(c.file("ran").exists())
        assertNull(vm.bangRun(card).note)
    }

    // ---- What runs ----

    @Test fun whatTheFormShowsArrivesByteForByte() {
        val lines = (1..200).map { "line $it: it's \"quoted\" \$HOME \$(date) \\ end  " }
        for (texts in listOf(
            listOf("cat <<'END' | tee out") + lines + "END",
            listOf("printf '%s\\n' 'one", "two  three' | tee out"),
            listOf("printf '%s' \"\$(printf 'a\\nb')y \\\$x 'q' é 日本\" | tee out"),
        )) computer("omp") { c ->
            val card = card(block(*texts.toTypedArray()))
            val command = texts.joinToString("\n")
            val ask = form(card)
            assertEquals("the whole of it is on the form", listOf(command), ask.steps.map { it.command })
            vm.confirmShellRun(ask, c.code)
            until("an end") { shell(card)?.running == false }
            assertEquals(shell(card)!!.line, "Ran as you, exit code 0.", shell(card)!!.line)
            val want = ProcessBuilder("bash", "-c", command.replace("| tee out", "")).directory(c.dir).start().inputStream.readBytes()
            assertTrue(want.isNotEmpty())
            assertEquals(want.decodeToString(), c.file("out").readText())
        }
    }

    @Test fun aCardThatChangedMeanwhileRunsNothing() = computer { c ->
        val card = card("Please run `! touch ran`")
        val ask = form(card)
        // The same command, in another folder now.
        vm.bangCards.seen("bang", pane.copy(cwd = "/elsewhere"), com.billmongan.herdrdroid.herdr.BangCommands.find("Please run `! touch ran`"), 2)
        vm.confirmShellRun(ask, c.code); still()
        assertEquals("Not run: this request was answered or has changed.", vm.notice)
        val other = card("Please run `! touch ran`")
        form(other)
        // The agent asks for something else: the form goes with its card.
        vm.bangCards.seen("bang", pane, com.billmongan.herdrdroid.herdr.BangCommands.find("Please run `! touch other`"), 3)
        assertNull(vm.bangCards.shellAsk)
        still()
        assertTrue(c.sent.isEmpty())
    }

    @Test fun charactersThatMisleadAreMarkedNamedAndNotRun() = computer { c ->
        assertEquals(listOf("U+202E right-to-left override"), oddNames("echo \u202eabc"))
        assertEquals("echo \u2039U+202E\u203Aabc", marked("echo \u202eabc"))
        assertEquals(listOf("U+200B zero width space"), oddNames("ec\u200bho"))
        assertEquals("a name all in another alphabet", listOf("U+0441 cyrillic small letter es", "U+0430 cyrillic small letter a"), oddNames("cd x && \u0441\u0430 y"))
        assertEquals("\u2039U+0441\u203Aat x", marked("\u0441at x"))
        assertEquals(emptyList<String>(), oddNames("echo 'é 日本 🙂'\n\techo b"))
        val card = card(block("echo a \u202e b", "touch ran"))
        vm.askShellRun(card)
        until("the form") { shell(card)?.running != true }
        val ask = checkNotNull(vm.bangCards.shellAsk)
        assertEquals(1, ask.odd.size)
        vm.confirmShellRun(ask, c.code); still()
        assertTrue(c.sent.isEmpty())
    }

    @Test fun severalRunInOrderOnOneCodeAndStopAtTheFirstThatFails() = computer("omp") { c ->
        val card = card(block("echo one | tee -a ran", "ls missing-file", "touch third"))
        run(card, c.code)
        val run = shell(card)!!
        assertTrue(run.line, "Command 2 of 3 ended with exit code" in run.line && "The rest did not run." in run.line)
        assertEquals(listOf(0, 1), run.parts.map { it.index })
        assertEquals("exit code 0" to "one\n", run.parts[0].state to run.parts[0].output)
        assertTrue("missing-file" in run.parts[1].output)
        assertEquals(1, c.calls)
        assertFalse(c.file("third").exists())
        assertEquals("the rest is offered, with a code of its own", listOf("touch third"), form(card).steps.map { it.command })
    }

    // ---- The link, the lock and the app ----

    @Test fun aLinkLostBeforeSendsNothing() = computer { c ->
        val card = card("Please run `! touch ran`")
        val ask = form(card)
        link(Link.OFFLINE)
        vm.confirmShellRun(ask, c.code)
        until("an end") { shell(card)?.running == false }
        assertEquals("Not run: the app isn't connected to this server.", shell(card)!!.line)
        assertTrue(c.sent.isEmpty())
        assertNull(vm.bangRun(card).note)
    }

    @Test fun aLinkLostWhileItRunsIsUnclearAndNothingIsSentAgain() = computer("omp") { c ->
        c.breaksAt = "started"
        val card = card(block("echo started; sleep 1; echo x >> ran", "touch second"))
        run(card, c.code)
        assertTrue(shell(card)!!.line, SHELL_UNCLEAR in shell(card)!!.line)
        until("the command ends without the app") { c.file("ran").exists() }
        link(Link.OFFLINE); still(); link(Link.CONNECTED); still()
        assertEquals("no second try", 1, c.sent.size)
        assertFalse("and nothing more starts", c.file("second").exists())
        assertEquals("the unclear one is not offered again", listOf("touch second"), form(card).steps.map { it.command })
    }

    @Test fun aLinkLostRightAfterSendingMayHaveRun() = computer { c ->
        c.breaksAt = "ok"
        val card = card("Please run `! echo x >> ran`")
        run(card, c.code)
        assertTrue(shell(card)!!.line, SHELL_UNCLEAR in shell(card)!!.line)
        assertEquals(MAY_HAVE_RUN, vm.bangRun(card).note)
        assertEquals("another try says so first", MAY_HAVE_RUN, form(card).note)
    }

    @Test fun aLinkLostAfterTheEndChangesNothing() = computer { c ->
        c.breaksAt = "\"exit\""
        val card = card("Please run `! echo x >> ran`")
        run(card, c.code); still()
        assertEquals("Ran as you, exit code 0.", shell(card)!!.line)
    }

    @Test fun anAppThatWasClosedKnowsItMayHaveRunAndHasNoForm() = computer { c ->
        val card = card("Please run `! echo up; sleep 2`")
        vm.confirmShellRun(form(card), c.code)
        until("it runs") { shell(card)?.output == "up" }
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val saved = app.getSharedPreferences("run-cards", 0).getString("marks", null)
        val next = BangCardStore({ saved })
        next.seen("bang", pane, listOf(card.request), 9)
        assertTrue(next.begun(next.cards.single()))
        assertNull(next.shellAsk)
        assertTrue(next.shells.isEmpty())
    }

    @Test fun aLockedPhoneSendsNothing() = computer { c ->
        val card = card("Please run `! touch ran`")
        val ask = form(card)
        state("locked", true)
        vm.confirmShellRun(ask, c.code); still()
        assertTrue(c.sent.isEmpty())
        vm.askShellRun(card)
        until("an answer") { shell(card)?.running == false }
        assertEquals("Not run: the app is locked.", shell(card)!!.line)
        state("locked", false)
        // Locked in the moment between the tap and the sending.
        vm.dismissBangCard(card)
        c.file("s.sh").writeText("touch ran\n")
        val script = card("Please run `! bash s.sh`")
        var reads = 0
        val find = intercept
        intercept = { x -> if ("base64" !in x) find(x) else {
            if (++reads == 2) state("locked", true)
            ExecResult(0, java.util.Base64.getEncoder().encodeToString("touch ran\n".toByteArray()), "")
        } }
        vm.confirmShellRun(form(script), c.code)
        until("an end") { shell(script)?.running == false }
        assertTrue(shell(script)!!.line, "the app is locked" in shell(script)!!.line)
        assertTrue(c.sent.isEmpty())
        assertFalse(c.file("ran").exists())
        state("locked", false)
        assertNull(vm.bangRun(script).note)
    }

    // ---- While it runs ----

    @Test fun aQuestionIsSaidAndStopEndsIt() = computer { c ->
        val card = card("Please run `! echo \"Go on?\"; read -r a; touch answered`")
        vm.confirmShellRun(form(card), c.code)
        until("output") { shell(card)?.output == "Go on?" }
        if (File("/proc/self/syscall").canRead()) until("it waits") { shell(card)?.line == SHELL_WAITS && shell(card)!!.terminal }
        vm.runBangCommand(card)
        assertEquals("Not run: it is running as you now. Stop that first.", vm.notice)
        assertNotNull(shell(card)!!.stop); shell(card)!!.stop!!()
        until("it stops") { shell(card)?.running == false }
        assertTrue(shell(card)!!.line, "The command was stopped." in shell(card)!!.line)
        assertFalse(c.file("answered").exists())
        assertEquals(MAY_HAVE_RUN, vm.bangRun(card).note)
    }

    @Test fun aProgramThatWantsATerminalOffersOne() = computer { c ->
        val card = card("Please run `! echo 'demo: a terminal is required to read the password'; exit 1`")
        run(card, c.code)
        assertTrue(shell(card)!!.line, shell(card)!!.terminal && "exit code 1" in shell(card)!!.line)
    }

    @Test fun aDismissedCardStartsNothingMore() = computer("omp") { c ->
        val card = card(block("echo up; sleep 1; touch first", "touch second"))
        vm.confirmShellRun(form(card), c.code)
        until("it runs") { shell(card)?.output == "up" }
        vm.dismissBangCard(card)
        until("the first ends") { c.file("first").exists() }
        until("the program ends") { c.process?.isAlive == false }
        assertFalse(c.file("second").exists())
        assertTrue(vm.bangCards.shells.isEmpty())
    }

    @Test fun addressesInTheOutputAreMaskedAndALongOneKeepsItsEnd() = computer { c ->
        val card = card("Please run `! seq 1 60000; echo demo@example.invalid`")
        run(card, c.code)
        val out = shell(card)!!.output
        assertFalse("demo@example.invalid" in out)
        assertTrue("\n60000\n" in out && out.startsWith("[The start is not shown.]") && out.length < 210_000)
    }
}
