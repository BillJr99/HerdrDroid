package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.19: a send's own check (the app lock, a question still open) is asked by the transport before every write it makes. */
class WriteAdmission2219Test {
    private class Wire(private val refusePrompt: Boolean = false) : Herdr.Commands {
        override val connection: Any = Any()
        val ran = mutableListOf<String>()
        override suspend fun bulk(command: String) = error("no bulk")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            ran += command
            return if (refusePrompt && "'agent' 'prompt'" in command) ExecResult(1, "", "no such agent") else ExecResult(0, "", "")
        }
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            ran += command
            return ExecResult(0, "$UPLOAD_MARKER\n/h/f\n0\nnosum\n", "")
        }
    }

    private fun herdr(wire: Wire, backend: Backend = Backend.TUI) =
        Herdr(HerdrSsh("127.0.0.1", 1, "fixture", Credentials(null, null), null, { null }), "/fixture/herdr", backend, "/fixture/hc", wire)

    private fun pane(agent: String? = "claude", status: Status = Status.IDLE) =
        Pane("p1", "tab", "w1", agent, status, "", "/fixture", terminalId = "t1")

    /** Runs [act] with a check that passes [allowed] times; the writes that went out and whether it was refused. */
    private fun run(wire: Wire, allowed: Int, act: suspend (() -> Boolean) -> Unit): Pair<Int, Boolean> = runBlocking {
        var asked = 0
        val refused = try { act { asked++ < allowed }; false } catch (_: WriteRevoked) { true }
        wire.ran.size to refused
    }

    @Test fun eachWayToSendAsksFirst() {
        val ways = listOf(pane() to Backend.TUI, pane(null, Status.UNKNOWN) to Backend.TUI, pane(status = Status.NEEDS_YOU) to Backend.TUI,
            pane() to Backend.CORE, pane(status = Status.NEEDS_YOU) to Backend.CORE)
        for ((pane, backend) in ways) for (allowed in 0..1) {
            val wire = Wire()
            assertEquals("$pane $backend", allowed to (allowed == 0),
                run(wire, allowed) { herdr(wire, backend).sendMessage(pane, "Yes", admission = it, clearBashMode = false) })
        }
    }

    /** herdr refuses the prompt, the app locks, and the text is not typed with `pane run` instead. */
    @Test fun theTypedFallbackAsksAgain() {
        val wire = Wire(refusePrompt = true)
        assertEquals(1 to true, run(wire, 1) { herdr(wire).sendMessage(pane(), "Yes", admission = it, clearBashMode = false) })
        assertTrue(wire.ran.single().contains("'agent' 'prompt'"))
        val open = Wire(refusePrompt = true)
        assertEquals(2 to false, run(open, 2) { herdr(open).sendMessage(pane(), "Yes", admission = it, clearBashMode = false) })
    }

    @Test fun eachTryOfAnUploadAsksFirst() {
        for (allowed in 0..1) {
            val wire = Wire()
            // One byte, but the computer reports none: the app writes it a second time.
            assertEquals(true, run(wire, allowed) { herdr(wire).uploadVerified("a.txt", byteArrayOf(1), admission = it) }.second)
            assertEquals(allowed, wire.ran.count { "inbox" in it && "sha256sum" in it })
        }
    }

    @Test fun aSendWithNoCheckGoesAsBefore() = runBlocking {
        val wire = Wire()
        herdr(wire).sendMessage(pane(), "Yes", clearBashMode = false)
        assertEquals(1, wire.ran.size)
    }
}
