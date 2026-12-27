package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.HerdrSsh
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/** Exercise the command sent over SSH, including the watchdog on the phone's stdin. */
class WatchScriptProcessTest {
    @get:org.junit.Rule val dir = org.junit.rules.TemporaryFolder()
    private val log get() = File(dir.root, "starts")
    private fun starts() = if (log.exists()) log.readLines().filter { it.isNotBlank() } else emptyList()
    private fun fake(name: String, body: String) = File(dir.root, name).apply {
        writeText("#!/bin/bash\n$body\n")
        check(setExecutable(true))
    }

    private fun watch(mode: String, timeout: Boolean = false, test: (Process) -> Unit) {
        val agent = if (timeout) "sleep 0.7; exit 1" else "exec sleep 30"
        fake("herdr", """
            echo "${'$'}${'$'} ${'$'}*" >> starts
            if [[ ${'$'}1 == agent ]]; then $agent; fi
            if [[ ${'$'}2 == wait-output ]]; then [[ $mode == legacy && ${'$'}* == *p2 ]]; exit; fi
            [[ ${'$'}2 == read && ${'$'}4 == --source && ${'$'}5 == visible ]] || exit 2
            case $mode in
                blocked) exec sleep 30 ;;
                partial) echo 'Enter to confirm · Esc to cancel'; [[ ${'$'}3 == p2 ]]; exit ;;
                failed) echo 'Enter to confirm · Esc to cancel'; exit 1 ;;
                later) if [[ ${'$'}3 == p2 ]]; then test -f seen || { touch seen; exit 0; }; fi ;;
                quiet) exit 0 ;;
            esac
            if [[ ${'$'}3 == p2 ]]; then echo 'Enter to confirm · Esc to cancel'; fi
        """.trimIndent())
        val ssh = HerdrSsh("127.0.0.1", 1, "fake", Credentials(null, null), null, { null })
        val client = Herdr(ssh, "herdr", Backend.TUI, null)
        val panes = listOf("p1", "p2").map { Pane(it, "t", "w", "claude", Status.WORKING, "", "/fixture") }
        val script = checkNotNull(client.waitScript(panes, if (timeout) 700 else 25_000, panes + panes))
        val command = if (mode == "mac") script.replace("BASH_VERSINFO[0]", "3") else script
        // SSH reads stdout only. Bash can report terminated background jobs on stderr.
        val pb = ProcessBuilder("bash", "-c", command).directory(dir.root)
        pb.environment()["PATH"] = dir.root.absolutePath + ":" + pb.environment()["PATH"]
        val proc = pb.start()
        try {
            test(proc)
            val pids = starts().map { it.substringBefore(' ').toLong() }
            val deadline = System.nanoTime() + 2_000_000_000
            while (pids.any(::alive) && System.nanoTime() < deadline) Thread.sleep(30)
            assertTrue("remaining children: " + pids.filter(::alive), pids.none(::alive))
        } finally {
            proc.outputStream.close()
            if (!proc.waitFor(2, TimeUnit.SECONDS)) proc.destroyForcibly()
        }
    }

    private fun alive(pid: Long) = ProcessBuilder("kill", "-0", pid.toString()).start().waitFor() == 0

    private fun wake(mode: String, passes: Int) = watch(mode) { proc ->
        val start = System.nanoTime()
        assertTrue(proc.waitFor(if (passes == 1) 1L else 3L, TimeUnit.SECONDS))
        val elapsed = (System.nanoTime() - start) / 1_000_000
        if (passes == 2) assertTrue("second pass at $elapsed ms", elapsed >= 1900)
        assertEquals("@@scr p2", proc.inputStream.bufferedReader().readText().trim())
        assertEquals(List(passes) { listOf("p1", "p2") }.flatten(),
            starts().filter { " pane read " in it }.map { it.split(' ')[3] })
        assertTrue(starts().none { "wait-output" in it })
    }

    @Test fun aFailedReadCannotWakeOrHideAnotherPanesMatch() = wake("partial", 1)
    @Test fun firstPassIsImmediate() = wake("first", 1)
    @Test fun aLaterDialogWakesOnTheNextPass() = wake("later", 2)

    @Test fun neitherAnEmptyScreenNorAFailedReadEndsTheWait() {
        for (mode in listOf("quiet", "failed")) watch(mode, timeout = true) { proc ->
            assertTrue(!proc.waitFor(350, TimeUnit.MILLISECONDS))
            assertTrue(proc.waitFor(2, TimeUnit.SECONDS))
            assertTrue(proc.exitValue() != 0)
            assertEquals("", proc.inputStream.bufferedReader().readText())
        }
    }

    @Test fun aClosedChannelInterruptsTheGapBetweenPasses() = watch("quiet") { proc ->
        val end = System.nanoTime() + 3_000_000_000
        while (starts().size < 4 && System.nanoTime() < end) Thread.sleep(20)
        assertEquals(2, starts().count { " pane read " in it })
        proc.outputStream.close()
        assertTrue(proc.waitFor(1, TimeUnit.SECONDS))
        assertEquals("", proc.inputStream.bufferedReader().readText())
    }

    @Test fun aClosedChannelStopsThePendingReadAndBothAgents() = watch("blocked") { proc ->
        val end = System.nanoTime() + 3_000_000_000
        while (starts().size < 3 && System.nanoTime() < end) Thread.sleep(20)
        assertEquals(2, starts().count { " agent wait " in it })
        assertEquals(1, starts().count { " pane read " in it })
        proc.outputStream.close()
        assertTrue(proc.waitFor(2, TimeUnit.SECONDS))
    }

    @Test fun aServerWithoutGnuGrepUsesPerl() {
        fake("grep", "exit 2")
        wake("mac", 1)
    }

    @Test fun multilineCaseAndUnicodeClassesMatchOnBothEngines() {
        assertTrue(WakePattern("codex").containsMatchIn("header\nENTER TO SUBMIT ALL\nfooter"))
        assertTrue(WakePattern("opencode").containsMatchIn("header\n┃\u00a0Questions\nfooter"))
        assertTrue(WakePattern("claude").containsMatchIn("header\n١ awaiting input\nfooter"))
        assertTrue(WakePattern("muse").containsMatchIn("Review answers before submit"))
    }

    @Test fun aServerWithoutEitherMatcherUsesNativeWaits() {
        fake("grep", "exit 2")
        fake("perl", "exit 2")
        watch("legacy") { proc ->
            assertTrue(proc.waitFor(2, TimeUnit.SECONDS))
            assertEquals("@@scr p2", proc.inputStream.bufferedReader().readText().trim())
            assertTrue(starts().none { " pane read " in it })
        }
    }
}

/** Compare both server matchers with the existing fixture expectation. */
internal class WakePattern(private val agent: String) {
    private val pattern = checkNotNull(screenWakeRegex(agent))

    fun containsMatchIn(text: String): Boolean {
        // Rust uses Unicode character classes by default. The JVM requires the U flag.
        val expected = Regex("(?U)$pattern").containsMatchIn(text)
        for (setup in listOf(SCREEN_GREP, SCREEN_PERL)) {
            val proc = ProcessBuilder("bash", "-c", setup + "; " + screenMatchCommand(pattern)).start()
            proc.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(text) }
            assertTrue(proc.waitFor(5, TimeUnit.SECONDS))
            assertEquals("$agent with $setup: " + proc.errorStream.bufferedReader().readText(),
                if (expected) 0 else 1, proc.exitValue())
        }
        return expected
    }
}
