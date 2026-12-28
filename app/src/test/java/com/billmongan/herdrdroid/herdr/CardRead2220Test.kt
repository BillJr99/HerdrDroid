package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.HerdrSsh
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 2.2.20: the pane's details and its screen come from one command, run here by a real shell, and are told apart exactly. */
class CardRead2220Test {
    @get:Rule val folder = TemporaryFolder()

    private fun run(script: String): Pair<Int, String> {
        val program = folder.newFile("herdr").apply { writeText("#!/bin/sh\n$script\n"); setExecutable(true) }
        val ssh = HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null })
        val p = ProcessBuilder("sh", "-c", Herdr(ssh, program.path).cardReadCommand("w1-1")).start()
        val out = p.inputStream.readBytes().toString(Charsets.UTF_8)
        return p.waitFor() to out
    }

    @Test fun theScreenComesBackByteForByte() {
        for (newline in listOf("", "\\n")) {
            folder.root.listFiles()?.forEach { it.delete() }
            val (exit, out) = run("""case "${'$'}2" in get) printf '{"a":1}$newline';; read) printf '  one\n\n\033[1mtwo\033[0m  \n';; esac""")
            assertEquals(0, exit)
            assertEquals("{\"a\":1}" to "  one\n\n\u001b[1mtwo\u001b[0m  \n", splitCardRead(out)?.let { it.first.trim() to it.second })
        }
    }

    @Test fun aFailedReadFailsTheWholeCommand() {
        assertEquals(7, run("""case "${'$'}2" in get) exit 7;; read) printf x;; esac""").first)
    }

    @Test fun aFailedScreenReadFailsTheWholeCommand() {
        assertEquals(7, run("""case "${'$'}2" in get) printf '{}';; read) exit 7;; esac""").first)
    }

    @Test fun outputWithoutTheMarkIsNoRead() = assertNull(splitCardRead("{\"a\":1}\n"))
}
