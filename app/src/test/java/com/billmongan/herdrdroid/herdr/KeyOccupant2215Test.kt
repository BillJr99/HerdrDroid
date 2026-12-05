package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.15 (Bill, 2026-12-04: "Clicking background says not sent the pane changed or something like that please fix
 * in 2.2.15 that is a made up blocker"). The key's occupant check ([sameKeyOccupant], [bindKey], [withKeyRebind]) on
 * `herdr pane get` records captured live from herdr 0.9.x: Claude Code 2.1.337 running `! sleep 300` in the
 * foreground and after Ctrl+B (one background shell), and a plain shell pane before and during a foreground job
 * started in another folder, where herdr's `foreground_cwd` follows the job (the title's user and host are
 * replaced). The old check ([sameOccupant], the card's) compared that folder and the agent session, so the same
 * agent reading differently in either was refused as "the pane changed".
 */
class KeyOccupant2215Test {
    private fun json(name: String): JSONObject =
        JSONObject(checkNotNull(javaClass.getResource("/panes/occupant-2215/$name.pane.json")).readText())
            .getJSONObject("result").getJSONObject("pane")

    /** A Herdr whose computer answers `pane get` with [answers] in turn (an exception: the read failed). */
    private class Seam(val answers: MutableList<Any>) : Herdr.Commands {
        override val connection: Any? = Any()
        var gets = 0
        override suspend fun bulk(command: String) = ExecResult(0, "", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            check(command.contains("'pane' 'get'")) { command }
            gets++
            return when (val a = answers.removeAt(0)) {
                is JSONObject -> ExecResult(0, JSONObject().put("result", JSONObject().put("pane", a)).toString(), "")
                else -> ExecResult(1, "", "timed out")
            }
        }
    }

    private fun herdr(seam: Seam) =
        Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, seam)

    private fun paneOf(p: JSONObject): Pane {
        val seam = Seam(mutableListOf(p))
        return runBlocking { checkNotNull(herdr(seam).boundOccupant(p.getString("pane_id"), seam.connection!!)).first }
    }

    private val foreground = json("claude-bang-foreground")
    private val backgrounded = json("claude-bg-shell")

    @Test fun theCapturedClaudeBeforeAndAfterCtrlBIsTheSameOccupant() {
        val a = paneOf(foreground)
        val b = paneOf(backgrounded)
        assertEquals("claude", a.agent)
        assertTrue(sameKeyOccupant(a, b))
        assertTrue(sameOccupant(a, b))
    }

    @Test fun herdrsForegroundFolderFollowsAForegroundJob() {
        val idle = json("shell-idle")
        val job = json("shell-fg-job")
        assertEquals(idle.getString("cwd"), job.getString("cwd"))
        assertNotEquals(idle.getString("foreground_cwd"), job.getString("foreground_cwd"))
        assertNotEquals(cardOccupantDigest(idle), cardOccupantDigest(job))
        assertNotEquals(paneOf(idle).cwd, paneOf(job).cwd)
    }

    /** The false refusal: the same Claude, read with its job's folder, a new session or after a pane move. */
    @Test fun theSameClaudeInAnotherFolderSessionOrTabIsStillTheSameKeyOccupant() {
        val was = paneOf(foreground)
        val variants = listOf(
            JSONObject(foreground.toString()).put("foreground_cwd", "/tmp"),
            JSONObject(foreground.toString()).put("agent_session",
                JSONObject(foreground.getJSONObject("agent_session").toString()).put("value", "0f6b1a52-6c0e-4d8e-9f3e-2b7a4c1d9e08")),
            JSONObject(foreground.toString()).apply { remove("agent_session") },
            JSONObject(foreground.toString()).put("tab_id", "w2:tZZ"),
        )
        for ((i, v) in variants.withIndex()) {
            val now = paneOf(v)
            assertFalse("case $i: the card's check refuses it", sameOccupant(was, now))
            assertTrue("case $i: the key's check does not", sameKeyOccupant(was, now))
        }
    }

    @Test fun anotherAgentOrANewTerminalIsStillAChange() {
        val was = paneOf(foreground)
        assertFalse(sameKeyOccupant(was, paneOf(JSONObject(foreground.toString()).put("agent", "codex").also {
            it.getJSONObject("agent_session").put("agent", "codex")
        })))
        assertFalse(sameKeyOccupant(was, paneOf(JSONObject(foreground.toString()).put("terminal_id", "term_0000000000000001"))))
        // A pane with no agent (a plain shell) is never a key's occupant.
        assertFalse(sameKeyOccupant(paneOf(json("shell-idle")), paneOf(json("shell-idle"))))
    }

    @Test fun bindingReadsAgainAfterAFailedReadAndRefusesOnlyAnotherAgent() = runBlocking {
        val was = paneOf(foreground)
        val moved = JSONObject(foreground.toString()).put("foreground_cwd", "/tmp")
        val seam = Seam(mutableListOf("fail", "fail", moved))
        val b = herdr(seam).bindKey("w2:pV1", seam.connection!!, was, pauseMs = 1)
        assertTrue(b.toString(), b is KeyBind.Bound)
        assertEquals(cardOccupantDigest(moved), (b as KeyBind.Bound).digest)
        assertEquals(3, seam.gets)

        val other = Seam(mutableListOf(JSONObject(foreground.toString()).put("agent", "codex"), foreground))
        assertEquals(KeyBind.Refused(KEY_OTHER_AGENT), herdr(other).bindKey("w2:pV1", other.connection!!, was, pauseMs = 1))
        assertEquals("another agent refuses at once", 1, other.gets)

        val failing = Seam(mutableListOf("fail", "fail", "fail"))
        assertEquals(KeyBind.Refused(KEY_UNREAD), herdr(failing).bindKey("w2:pV1", failing.connection!!, was, pauseMs = 1))

        val scrolled = JSONObject(foreground.toString()).put("scroll", JSONObject().put("offset_from_bottom", 4))
        val stays = Seam(mutableListOf(scrolled, scrolled, scrolled))
        assertEquals(KeyBind.Refused(KEY_SCROLLED), herdr(stays).bindKey("w2:pV1", stays.connection!!, was, pauseMs = 1))
        val returns = Seam(mutableListOf(scrolled, foreground))
        assertTrue(herdr(returns).bindKey("w2:pV1", returns.connection!!, was, pauseMs = 1) is KeyBind.Bound)
    }

    @Test fun theComputersRefusalIsRetriedWithAFreshDigestOnlyForTheSameAgent() = runBlocking {
        val was = paneOf(foreground)
        val bound = KeyBind.Bound(was, cardOccupantDigest(foreground))
        val moved = JSONObject(foreground.toString()).put("foreground_cwd", "/tmp")
        val seam = Seam(mutableListOf(moved))
        val digests = mutableListOf<String>()
        val went = herdr(seam).withKeyRebind("w2:pV1", seam.connection!!, bound) { d ->
            digests += d
            if (d != cardOccupantDigest(moved)) throw OccupantChanged()
            true
        }
        assertTrue(went)
        assertEquals(listOf(cardOccupantDigest(foreground), cardOccupantDigest(moved)), digests)

        val replaced = Seam(mutableListOf(JSONObject(foreground.toString()).put("terminal_id", "term_0000000000000001")))
        var tries = 0
        val thrown = runCatching {
            herdr(replaced).withKeyRebind("w2:pV1", replaced.connection!!, bound) { _ -> tries++; throw OccupantChanged() }
        }.exceptionOrNull()
        assertTrue(thrown is OccupantChanged)
        assertEquals("no retry for a new terminal", 1, tries)

        val flapping = Seam(mutableListOf(foreground, foreground, foreground))
        var sent = 0
        val gaveUp = runCatching {
            herdr(flapping).withKeyRebind("w2:pV1", flapping.connection!!, bound) { _ -> sent++; throw OccupantChanged() }
        }.exceptionOrNull()
        assertTrue(gaveUp is OccupantChanged)
        assertEquals("one try and two retries", 3, sent)
    }
}
