package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.HerdrSsh
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * 2.3.6 (point 12, M2): the watch helper's own script, run against a fake herdr on a real shell.
 * It starts one state wait and one screen wait per pane, and nothing outlives a closed stdin: the
 * watchdog reads fd 3 and stops every child within two seconds.
 */
class WatchScriptProcessTest {
    @Test fun theWaitScriptStartsEachPaneOnceAndDiesWithinTwoSecondsOfStdinClosing() {
        val dir = Files.createTempDirectory("hd-watch-script").toFile()
        val log = File(dir, "starts.log")
        File(dir, "herdr").apply {
            writeText("#!/bin/bash\necho \"\$\$ \$*\" >> ${shq(log.absolutePath)}\nsleep 30\n")
            setExecutable(true)
        }
        val ssh = HerdrSsh("127.0.0.1", 1, "fake", Credentials(null, null), null, { null })
        val client = Herdr(ssh, "herdr", Backend.TUI, null)
        val panes = listOf(pane("p1", "claude"), pane("p2", "claude"))
        val script = checkNotNull(client.waitScript(panes, 25_000, panes))
        val pb = ProcessBuilder("bash", "-c", script)
        pb.environment().put("PATH", dir.absolutePath + ":" + pb.environment().getOrDefault("PATH", "/usr/bin:/bin"))
        pb.redirectErrorStream(true)
        val proc = pb.start()
        try {
            val lines = awaitStarts(log, 4, 10_000)
            // Each pane gets one agent wait and one screen wait.
            assertEquals(4, lines.size)
            // The phone is gone: stdin closes, so every wait must be stopped at once.
            proc.outputStream.close()
            assertTrue("the script ends within 2 s of stdin closing", proc.waitFor(2, TimeUnit.SECONDS))
            val pids = lines.map { it.substringBefore(' ').toLong() }
            val deadline = System.currentTimeMillis() + 2_000
            while (pids.any { alive(it) } && System.currentTimeMillis() < deadline) Thread.sleep(50)
            assertTrue("every herdr child is gone: ${pids.filter { alive(it) }}", pids.none { alive(it) })
        } finally {
            proc.destroy()
            dir.deleteRecursively()
        }
    }

    /** The fake herdr's start lines, waited for up to [timeoutMs]. */
    private fun awaitStarts(log: File, want: Int, timeoutMs: Long): List<String> {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (log.exists()) {
                val lines = log.readLines().filter { it.isNotBlank() }
                if (lines.size >= want) return lines
            }
            Thread.sleep(50)
        }
        return log.readLines().filter { it.isNotBlank() }
    }

    private fun alive(pid: Long): Boolean =
        ProcessBuilder("kill", "-0", pid.toString()).start().waitFor() == 0

    private fun pane(id: String, agent: String) =
        Pane(id, "t", "w", agent, Status.WORKING, "", "/fixture")
}
